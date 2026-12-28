package com.summit.kernel.tools.search;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpResume;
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
 *
 * <p>{@code scope} narrows the candidate set before ranking: {@code local} keeps this run's own tools,
 * {@code mcp:<serverName>} keeps the tools of one connected MCP server, and several entries keep their
 * union. An entry that names nothing is never widened to every source — the answer says so and lists
 * the servers that do exist.</p>
 */
public class SearchToolExecutor implements ToolExecutor {

    /** Tool name; referenced by the assembled prompt, so a replacement must keep it. */
    public static final String NAME = KernelTools.SEARCH;

    /** Maximum number of distinct keywords accepted in a single batch lookup. */
    public static final int MAX_KEYWORDS = 10;

    /** {@code scope} entry selecting this run's own tools. */
    private static final String SCOPE_LOCAL = "local";

    /** Prefix of a {@code scope} entry selecting one connected MCP server. */
    private static final String SCOPE_MCP = "mcp:";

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
        List<String> servers = serverNames(toolExecution);

        if (query.scopes().unresolvedIn(servers)) {
            // An unusable scope is never widened to a global search: the model asked for one source, so
            // it gets nothing plus the names that exist instead of an answer to another question.
            return response(query, List.of(), 0, servers);
        }

        Set<String> remote = query.scopes().wantsAnyServer() ? remoteNames(toolExecution) : Set.of();
        List<ToolDefinition<?>> matched = callableTools(toolExecution, query.scopes()).values().stream()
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

        return response(query, tools, matched.size(), null);
    }

    private ToolExecuteResult response(SearchQuery query, List<SearchedTool> tools, int total,
                                       List<String> servers) throws JsonProcessingException {
        SearchToolResult result = new SearchToolResult(
                query.keyword(),
                query.echoedKeywords(),
                query.scopes().echoed(),
                total,
                tools.size(),
                tools,
                servers);
        return ToolExecuteResult.success(objectMapper.writeValueAsString(result));
    }

    /**
     * The servers this request publishes — the same list the prompt shows the model, so a scope that
     * names a server with no tools to contribute is unusable for exactly the reason the model can see.
     */
    private static List<String> serverNames(ToolExecution toolExecution) {
        return toolExecution.requireAccessScope().requireMcpToolScope().resumes().stream()
                .map(McpResume::name)
                .toList();
    }

    /**
     * The tools callable in this run: the static registry unioned with this request's MCP scope. On
     * a name collision the static tool wins, matching the model request's visibility rule.
     *
     * <p>The callable set is further narrowed by this round's {@link ToolSpec} (whitelist plus
     * blacklist) and by {@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}, the same rule
     * the execution-time policy enforces — a restricted run is never shown a tool it cannot run,
     * and is never hidden a tool it could. The {@code scope} of the lookup narrows the two sources
     * here, before any ranking, so a narrower lookup reports its own total and spends its own
     * {@code maxMatches} budget.
     */
    private Map<String, ToolDefinition<?>> callableTools(ToolExecution toolExecution, ScopeSelection scopes) {
        Map<String, ToolDefinition<?>> tools = new LinkedHashMap<>();
        ToolAccessScope access = toolExecution.requireAccessScope();
        ToolSpec toolSpec = access.toolSpec();
        WorkspaceAccessMode accessMode = workspaceAccessMode(access);

        // The registry is optional: a run without one falls back to its own MCP scope instead of
        // failing, which is also how the visibility test exercises the MCP layer alone.
        ToolRegistry registry = toolRegistry.get();
        if (scopes.wantsLocal() && registry != null && registry.getTools() != null) {
            registry.getTools().forEach((name, tool) -> {
                if (isStaticToolCallable(tool, toolSpec, accessMode)) {
                    tools.put(name, tool);
                }
            });
        }

        if (scopes.wantsAnyServer()) {
            Set<String> scopedServers = scopes.servers();
            McpToolScope scope = access.requireMcpToolScope();
            scope.getTools().forEach(tool -> {
                if (!scopes.wantsEveryServer() && !scopedServers.contains(scope.serverOf(tool.name()))) {
                    return;
                }
                // The static registry wins a name collision: even when the static one is blocked this
                // round, a same-named remote tool must not slip in as its replacement.
                if (registry != null && registry.getTool(tool.name()) != null) {
                    return;
                }
                if (isRemoteToolCallable(tool, toolSpec, accessMode)) {
                    tools.putIfAbsent(tool.name(), tool);
                }
            });
        }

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
        return new SearchQuery(keyword, effectiveTerms, echoedKeywords, scopesOf(argument.get("scope")));
    }

    /**
     * Parses {@code scope}: one string or a list of them, each {@code local} or {@code mcp:<serverName>}.
     *
     * <p>A value of the wrong shape — a number, an object, an empty or all-blank list — carries no
     * source and degrades to "every source", the way a malformed keyword degrades to listing
     * everything. Well-formed entries naming neither form are kept as rejected instead of dropped:
     * answering with every tool after the model asked for one source would answer a question it did
     * not ask. Entries are not capped the way keywords are — narrowing costs nothing extra.</p>
     */
    private static ScopeSelection scopesOf(JsonNode node) {
        List<String> entries = scopeEntries(node);
        if (entries.isEmpty()) {
            return ScopeSelection.NONE;
        }
        Set<Scope> scopes = new LinkedHashSet<>();
        Set<String> echoed = new LinkedHashSet<>();
        Set<String> rejected = new LinkedHashSet<>();
        for (String entry : entries) {
            if (SCOPE_LOCAL.equalsIgnoreCase(entry)) {
                scopes.add(Scope.LOCAL);
                echoed.add(SCOPE_LOCAL);
                continue;
            }
            String server = entry.regionMatches(true, 0, SCOPE_MCP, 0, SCOPE_MCP.length())
                    ? entry.substring(SCOPE_MCP.length()).strip()
                    : "";
            if (server.isEmpty()) {
                rejected.add(entry);
                echoed.add(entry);
                continue;
            }
            scopes.add(new Scope(true, server));
            echoed.add(SCOPE_MCP + server);
        }
        return new ScopeSelection(List.copyOf(scopes), List.copyOf(echoed), List.copyOf(rejected));
    }

    /** The non-blank text entries of the argument, whether it arrived as one string or a list. */
    private static List<String> scopeEntries(JsonNode node) {
        List<String> entries = new ArrayList<>();
        if (node == null || node.isNull()) {
            return entries;
        }
        if (node.isArray()) {
            node.forEach(item -> collectScopeEntry(entries, item));
        } else {
            collectScopeEntry(entries, node);
        }
        return entries;
    }

    private static void collectScopeEntry(List<String> entries, JsonNode node) {
        if (node == null || !node.isTextual()) {
            return;
        }
        String entry = node.asText("").strip();
        if (!entry.isEmpty()) {
            entries.add(entry);
        }
    }

    private static String normalizeKeyword(JsonNode node) {
        if (node == null || node.isNull() || node.isContainerNode()) {
            return "";
        }
        return node.asText("").toLowerCase(Locale.ROOT).strip();
    }

    private record SearchQuery(String keyword, List<String> terms, List<String> echoedKeywords,
                               ScopeSelection scopes) {
        private static final SearchQuery EMPTY = new SearchQuery("", List.of(), null, ScopeSelection.NONE);
    }

    /**
     * One usable {@code scope} entry. The record keeps the two vocabularies apart instead of letting a
     * parser infer them from the text: a server name is only ever read out of the {@code mcp:} form,
     * so no server name can displace the {@code local} keyword.
     */
    private record Scope(boolean mcp, String body) {
        private static final Scope LOCAL = new Scope(false, "");
    }

    /**
     * The parsed {@code scope} argument: the sources a lookup is narrowed to, the entries echoed back
     * to the caller, and the entries naming no source at all.
     */
    private record ScopeSelection(List<Scope> scopes, List<String> echoed, List<String> rejected) {

        private static final ScopeSelection NONE = new ScopeSelection(List.of(), null, List.of());

        private boolean narrowed() {
            return !scopes.isEmpty() || !rejected.isEmpty();
        }

        private boolean wantsLocal() {
            return !narrowed() || scopes.contains(Scope.LOCAL);
        }

        private boolean wantsEveryServer() {
            return !narrowed();
        }

        private boolean wantsAnyServer() {
            return wantsEveryServer() || scopes.stream().anyMatch(Scope::mcp);
        }

        private Set<String> servers() {
            Set<String> names = new LinkedHashSet<>();
            scopes.stream().filter(Scope::mcp).forEach(scope -> names.add(scope.body()));
            return names;
        }

        /** Whether an entry names nothing usable: neither {@code local} nor a published server. */
        private boolean unresolvedIn(Collection<String> knownServers) {
            return !rejected.isEmpty()
                    || servers().stream().anyMatch(server -> !knownServers.contains(server));
        }
    }

    private record RankedTool(ToolDefinition<?> tool, int rank) {
    }

    /**
     * Body of one search. {@code keyword} is always echoed for backward compatibility;
     * {@code keywords} is included only when a batch {@code keywords} query was supplied, {@code scope}
     * only when the lookup narrowed by source, and {@code servers} only when a scope entry named no
     * published server — nothing was searched then, and the list is what the model retries with.
     */
    private record SearchToolResult(
            String keyword,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> keywords,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> scope,
            int total,
            int returned,
            List<SearchedTool> tools,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> servers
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
