package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conf.SkillConfig;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.workspace.WorkspaceOptions;
import lombok.Builder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A batch of tool calls for one agent turn.
 *
 * <p>The tool admission lives in {@link #toolSpec} only. A parallel {@code allowedTools} list used to
 * sit next to it and served as a fallback when no spec was given; the single production construction
 * site passed both, so the fallback never ran, while most tests passed only the fallback and
 * therefore exercised a branch production never reaches.</p>
 */

@Builder
public record ToolExecuteCommand(List<ToolCallRequest> requests,
                                 String executionId,
                                 Workspace workspace,
                                 Map<String, Object> attributes,
                                 Map<String, Object> eventMetaData,
                                 ToolSpec toolSpec,
                                 String responseId,
                                 McpToolScope mcpToolScope,
                                 SkillConfig skillConfig,
                                 WorkspaceOptions workspaceOptions,
                                 ExecutionControlSignal signal
) {


    public ToolExecuteCommand {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
        skillConfig = snapshotSkillConfig(skillConfig);
    }

    /** Copies the Skill roots so a caller mutating its own config cannot rewrite an in-flight batch. */
    private static SkillConfig snapshotSkillConfig(SkillConfig source) {
        if (source == null) return null;
        List<Path> paths = source.getPaths();
        return new SkillConfig(paths == null ? null : List.copyOf(paths));
    }

    /**
     * The admission spec of this batch, never {@code null}: an absent request-level spec means
     * "no application tool is admitted", which is exactly an empty {@link ToolSpec}.
     */
    public ToolSpec requireToolSpec() {
        return toolSpec == null ? ToolSpec.builder().build() : toolSpec;
    }

    /**
     * The MCP tools of the originating request, never {@code null}.
     */
    public McpToolScope mcpToolScope() {
        return mcpToolScope == null ? McpToolScope.EMPTY : mcpToolScope;
    }

    /** This batch with its calls replaced; every other field is carried over unchanged. */
    public ToolExecuteCommand withRequests(List<ToolCallRequest> newRequests) {
        return new ToolExecuteCommand(newRequests, executionId, workspace, attributes, eventMetaData,
                toolSpec, responseId, mcpToolScope, skillConfig, workspaceOptions, signal);
    }

    /**
     * Resolves a tool of this batch: the framework loop-completion entry, then the static registry,
     * then the request's MCP scope. The completion entry is answered from the framework definition
     * first — it is the loop's own contract, so neither a registry entry of the same name nor an MCP
     * tool can shadow it, and the model is served it regardless (see {@link ToolVisibility}). The
     * static registry beats the scope so a request-level remote tool cannot shadow a built-in.
     */
    public ToolDefinition<?> resolve(ToolRegistry registry, String toolName) {
        if (ExecutionFinishTool.NAME.equals(toolName)) {
            return ExecutionFinishTool.definition();
        }
        ToolDefinition<?> registered = registry.getTool(toolName);
        if (registered != null) {
            return registered;
        }
        return mcpToolScope().getTool(toolName);
    }
}
