package com.summit.kernel.tools.search;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.*;
import com.summit.core.utils.TextUtil;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import lombok.NonNull;

import java.util.*;
import java.util.function.Supplier;

/**
 * Finds the tools callable in this run by keyword(s) and returns them flat, schemas included.
 *
 * <p>Two sources: the process-wide {@link ToolRegistry} (both the tools this run declares and the
 * ones it discloses on demand) and this request's {@link McpToolScope}. A tool of either is declared
 * to the model only when the whitelist names it — remote tool names exist only after the server
 * handshake, so they cannot be pre-declared in the request's tool list, while an on-demand tool is
 * declared exactly not to be. The model looks them up here (single {@code keyword} or batched
 * {@code keywords}), which hands it a schema that would otherwise be paid for in every round's tool
 * list.
 *
 * <p>A lookup changes nothing: remote tools are never declared on their own and on-demand tools stay
 * undeclared, so the model-facing tool list stays the same however much is looked up. Each hit names
 * the gateway to call it through when it is not declared, which is how the model knows the path.</p>
 */
public class SearchToolExecutor implements ToolExecutor {

    /** Tool name; referenced by the assembled prompt, so a replacement must keep it. */
    public static final String NAME = KernelTools.SEARCH;

    /** Maximum number of distinct keywords accepted in a single batch lookup. */
    static final int MAX_KEYWORDS = 10;

    private static final int MIN_MATCHES = 1;
    private static final int RANK_EXACT_OR_SUFFIX_NAME = 0;
    private static final int RANK_NAME_CONTAINS = 1;
    private static final int RANK_DESCRIPTION_CONTAINS = 2;
    private static final int RANK_NO_MATCH = Integer.MAX_VALUE;

    private final ObjectMapper objectMapper;
    /** Resolved lazily: the registry holds this tool, so an eager reference would close a cycle. */
    private final Supplier<ToolRegistry> toolRegistry;
    private final int maxMatches;

    public SearchToolExecutor(ObjectMapper objectMapper, Supplier<ToolRegistry> toolRegistry, int maxMatches) {
        this.objectMapper = objectMapper;
        this.toolRegistry = toolRegistry;
        this.maxMatches = Math.max(maxMatches, MIN_MATCHES);
    }

    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution toolExecution) {
        try {
            return search(toolExecution);
        } catch (Exception e) {
            return ToolExecuteResult.err("search_tool failed: " + e);
        }
    }

    private ToolExecuteResult search(ToolExecution toolExecution) throws JsonProcessingException {
        SearchQuery query = queryOf(toolExecution);

        Set<String> remote = remoteNames(toolExecution);
        List<ToolDefinition<?>> matched = callableTools(toolExecution).values().stream()
                .map(tool -> new RankedTool(tool, matchRank(tool, query.terms())))
                .filter(entry -> entry.rank() != RANK_NO_MATCH)
                .sorted(Comparator.comparingInt(RankedTool::rank)
                        .thenComparing(entry -> entry.tool().name()))
                .map(RankedTool::tool)
                .toList();

        List<SearchedTool> tools = matched.stream()
                .limit(maxMatches)
                .map(tool -> new SearchedTool(tool.name(), TextUtil.collapse(tool.description()),
                        TextUtil.collapse(tool.parametersJsonSchema()), tool.readOnly(),
                        gatewayOf(tool, remote, toolExecution)))
                .toList();

        SearchToolResult result = new SearchToolResult(
                query.keyword(),
                query.echoedKeywords(),
                matched.size(),
                tools.size(),
                tools);
        return ToolExecuteResult.success(objectMapper.writeValueAsString(result));
    }

    /**
     * The tools callable in this run: the static registry unioned with this request's MCP scope. On
     * a name collision the static tool wins, matching the model request's visibility rule.
     *
     * <p>The callable set is further narrowed by this round's {@link ToolSpec} (whitelist plus
     * blacklist) and by {@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}, the same rule
     * the execution-time policy enforces — a restricted run is never shown a tool it cannot run,
     * and is never hidden a tool it could.
     */
    private Map<String, ToolDefinition<?>> callableTools(ToolExecution toolExecution) {
        Map<String, ToolDefinition<?>> tools = new LinkedHashMap<>();
        ToolAccessScope access = toolExecution.requireAccessScope();
        ToolSpec toolSpec = access.toolSpec();
        WorkspaceAccessMode accessMode = workspaceAccessMode(access);

        // The registry is optional: a run without one falls back to its own MCP scope instead of
        // failing, which is also how the visibility test exercises the MCP layer alone.
        ToolRegistry registry = toolRegistry.get();
        if (registry != null && registry.getTools() != null) {
            registry.getTools().forEach((name, tool) -> {
                if (isStaticToolCallable(tool, toolSpec, accessMode)) {
                    tools.put(name, tool);
                }
            });
        }

        McpToolScope scope = access.requireMcpToolScope();
        scope.getTools().forEach(tool -> {
            // The static registry wins a name collision: even when the static one is blocked this
            // round, a same-named remote tool must not slip in as its replacement.
            if (registry != null && registry.getTool(tool.name()) != null) {
                return;
            }
            if (isRemoteToolCallable(tool, toolSpec, accessMode)) {
                tools.putIfAbsent(tool.name(), tool);
            }
        });

        return tools;
    }

    /** A static tool must be executable this round (whitelist, not blacklisted) and under the workspace tier. */
    private static boolean isStaticToolCallable(ToolDefinition<?> tool, ToolSpec toolSpec,
                                                WorkspaceAccessMode accessMode) {
        if (toolSpec != null && !tool.executableUnder(toolSpec)) {
            return false;
        }
        return tool.executableUnderWorkspace(accessMode);
    }

    /** A remote tool has no whitelist entry to check — the blacklist and the workspace tier decide. */
    private static boolean isRemoteToolCallable(ToolDefinition<?> tool, ToolSpec toolSpec,
                                                WorkspaceAccessMode accessMode) {
        if (tool.forbiddenBy(toolSpec)) {
            return false;
        }
        return tool.executableUnderWorkspace(accessMode);
    }

    private static WorkspaceAccessMode workspaceAccessMode(ToolAccessScope access) {
        WorkspaceOptions options = access.workspaceOptions();
        return options == null ? null : options.getAccessMode();
    }

    /**
     * The gateway a hit must be called through, or {@code null} when the tool is declared to this run
     * and callable directly.
     *
     * <p>A hit is deferred exactly when this round's whitelist does not name it: kernel tools are
     * always declared, and a remote tool lives outside the whitelist by construction. Deciding it
     * here rather than letting the model infer it from two flags keeps one answer per hit.</p>
     */
    private static String gatewayOf(ToolDefinition<?> tool, Set<String> remote, ToolExecution toolExecution) {
        if (remote.contains(tool.name())) {
            return ToolGateway.NAME;
        }
        ToolSpec toolSpec = toolExecution.requireAccessScope().toolSpec();
        List<String> whitelist = toolSpec == null ? null : toolSpec.getToolList();
        return tool.visibleToModel(whitelist) ? null : ToolGateway.NAME;
    }

    /** Names of the scope tools that won no collision with a static tool: only these go through the gateway. */
    private Set<String> remoteNames(ToolExecution toolExecution) {
        ToolRegistry registry = toolRegistry.get();
        Set<String> names = new HashSet<>();
        toolExecution.requireAccessScope().requireMcpToolScope().getTools().forEach(tool -> {
            if (registry == null || registry.getTool(tool.name()) == null) {
                names.add(tool.name());
            }
        });
        return names;
    }

    /**
     * Scores a tool against the active search terms: lower rank sorts earlier.
     *
     * <p>An empty term list means "list everything", so every tool receives the same rank and falls
     * back to alphabetical order. Otherwise, the best (lowest) rank across all terms wins: exact or
     * {@code _}-delimited suffix name match &gt; name substring &gt; description substring.
     */
    private static int matchRank(ToolDefinition<?> tool, List<String> terms) {
        if (terms.isEmpty()) {
            return RANK_EXACT_OR_SUFFIX_NAME;
        }
        String nameLower = tool.name().toLowerCase(Locale.ROOT);
        String description = tool.description();
        String descLower = description == null ? "" : description.toLowerCase(Locale.ROOT);
        int best = RANK_NO_MATCH;
        for (String term : terms) {
            int rank = singleTermRank(nameLower, descLower, term);
            if (rank < best) {
                best = rank;
                if (best == RANK_EXACT_OR_SUFFIX_NAME) {
                    break;
                }
            }
        }
        return best;
    }

    private static int singleTermRank(String nameLower, String descLower, String term) {
        if (nameLower.equals(term) || nameLower.endsWith("_" + term)) {
            return RANK_EXACT_OR_SUFFIX_NAME;
        }
        if (nameLower.contains(term)) {
            return RANK_NAME_CONTAINS;
        }
        if (descLower.contains(term)) {
            return RANK_DESCRIPTION_CONTAINS;
        }
        return RANK_NO_MATCH;
    }

    /**
     * Missing arguments, blank arguments, an empty object, and missing/empty keyword(s) all mean
     * "list everything": a malformed argument must not turn a lookup into a failed round.
     */
    private SearchQuery queryOf(ToolExecution toolExecution) {
        String args = toolExecution.getArgs();
        if (args == null || args.isBlank()) {
            return SearchQuery.EMPTY;
        }
        JsonNode argument;
        try {
            argument = objectMapper.readTree(args);
        } catch (JsonProcessingException malformed) {
            return SearchQuery.EMPTY;
        }
        if (argument == null || !argument.isObject()) {
            return SearchQuery.EMPTY;
        }

        String keyword = normalizeKeyword(argument.get("keyword"));
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        if (!keyword.isEmpty()) {
            terms.add(keyword);
        }

        boolean fromKeywordsArray = false;
        JsonNode keywordsNode = argument.get("keywords");
        if (keywordsNode != null && keywordsNode.isArray()) {
            for (JsonNode item : keywordsNode) {
                if (terms.size() >= MAX_KEYWORDS) {
                    break;
                }
                String normalized = normalizeKeyword(item);
                if (!normalized.isEmpty()) {
                    terms.add(normalized);
                    fromKeywordsArray = true;
                }
            }
        }

        List<String> effectiveTerms = List.copyOf(terms);
        List<String> echoedKeywords = fromKeywordsArray ? effectiveTerms : null;
        return new SearchQuery(keyword, effectiveTerms, echoedKeywords);
    }

    private static String normalizeKeyword(JsonNode node) {
        if (node == null || node.isNull() || node.isContainerNode()) {
            return "";
        }
        return node.asText("").toLowerCase(Locale.ROOT).strip();
    }

    private record SearchQuery(String keyword, List<String> terms, List<String> echoedKeywords) {
        private static final SearchQuery EMPTY = new SearchQuery("", List.of(), null);
    }

    private record RankedTool(ToolDefinition<?> tool, int rank) {
    }

    /**
     * Body of one search. {@code keyword} is always echoed for backward compatibility;
     * {@code keywords} is included only when a batch {@code keywords} query was supplied.
     */
    private record SearchToolResult(
            String keyword,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> keywords,
            int total,
            int returned,
            List<SearchedTool> tools
    ) {
    }

    /**
     * A hit including its schema. {@code gateway} names the entry to call it through — remote tools
     * and tools disclosed on demand alike — and is omitted when the tool is declared and callable
     * directly.
     */
    private record SearchedTool(String name, String description, String parameters, boolean readOnly,
                                @JsonInclude(JsonInclude.Include.NON_NULL) String gateway) {
    }
}
