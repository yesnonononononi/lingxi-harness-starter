package com.summit.kernel.tools.search;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolGateway;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.*;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import lombok.NonNull;

import java.util.*;
import java.util.function.Supplier;

/**
 * Finds the tools callable in this run by keyword and returns them flat, schemas included.
 *
 * <p>Two sources: the process-wide {@link ToolRegistry} and this request's {@link McpToolScope}.
 * Remote tool names only exist after the server handshake, so they cannot be pre-declared in the
 * request's tool list — the model looks one up here instead.
 *
 * <p>A lookup changes nothing: remote tools are never declared on their own but called through
 * {@link McpToolGateway}, so the model-facing tool list stays the same however much is looked up.
 * Each hit says whether it is remote, which is how the model knows to call it through the gateway.
 */
public class SearchToolExecutor implements ToolExecutor {

    /** Tool name; referenced by the assembled prompt, so a replacement must keep it. */
    public static final String NAME = KernelTools.SEARCH;

    private static final int MIN_MATCHES = 1;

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
        String keyword = keywordOf(toolExecution).toLowerCase(Locale.ROOT).strip();

        Set<String> remote = remoteNames(toolExecution);
        List<ToolDefinition<?>> matched = callableTools(toolExecution).values().stream()
                .filter(tool -> matches(tool, keyword))
                .sorted(Comparator.comparing(ToolDefinition::name))
                .toList();


        List<SearchedTool> tools = matched.stream()
                .limit(maxMatches)
                .map(tool -> new SearchedTool(tool.name(), normalize(tool.description()),
                        normalize(tool.parametersJsonSchema()), tool.readOnly(), remote.contains(tool.name())))
                .toList();

        SearchToolResult result = new SearchToolResult(
                keyword,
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
        if (toolSpec != null && tool.forbiddenBy(toolSpec)) {
            return false;
        }
        return tool.executableUnderWorkspace(accessMode);
    }

    private static WorkspaceAccessMode workspaceAccessMode(ToolAccessScope access) {
        WorkspaceOptions options = access.workspaceOptions();
        return options == null ? null : options.getAccessMode();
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

    private static boolean matches(ToolDefinition<?> tool, String keyword) {
        if (keyword.isEmpty()) {
            return true;
        }
        if (tool.name().toLowerCase(Locale.ROOT).contains(keyword)) {
            return true;
        }
        String description = tool.description();
        return description != null && description.toLowerCase(Locale.ROOT).contains(keyword);
    }

    /**
     * Missing arguments, blank arguments, an empty object and a missing keyword all mean "list
     * everything": a malformed argument must not turn a lookup into a failed round.
     */
    private String keywordOf(ToolExecution toolExecution) {
        String args = toolExecution.getArgs();
        if (args == null || args.isBlank()) {
            return "";
        }
        JsonNode argument;
        try {
            argument = objectMapper.readTree(args);
        } catch (JsonProcessingException malformed) {
            return "";
        }
        if (argument == null || !argument.isObject()) {
            return "";
        }
        JsonNode keyword = argument.get("keyword");
        return keyword == null || keyword.isNull() ? "" : keyword.asText("");
    }

    private static String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    /** Body of one search. {@code keyword} is echoed back so a follow-up narrows from a known state. */
    private record SearchToolResult(
            String keyword,
            int total,
            int returned,
            List<SearchedTool> tools
    ) {
    }

    /**
     * A hit including its schema. {@code remote} hits are called through the gateway, with this
     * {@code name} and arguments following {@code parameters}; the others are called directly.
     */
    private record SearchedTool(String name, String description, String parameters, boolean readOnly, boolean remote) {
    }
}
