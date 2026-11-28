package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conf.SkillConfig;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.workspace.WorkspaceOptions;
import lombok.Builder;
import lombok.Data;

import java.util.Map;

@Builder
@Data
public class ToolExecution {
    private String id;
    private ToolDefinition<? extends ToolExecutor> toolDefinition;
    private String args;
    private final String executionId;
    private final int requestIndex;
    private final ExecutionControlSignal signal;
    /** Identity of the model invocation that requested this tool, retained across approval. */
    private String responseId;
    /** Id of the agent request (turn) this tool call belongs to. */
    private String turnId;
    private Workspace workspace;
    /** Host-side Skill resource root of this request; independent of the tool workspace. */
    private SkillConfig skillConfig;
    /** Opaque attributes carried from the originating {@code AgentRequest} down to the tool. */
    @Builder.Default
    private Map<String, Object> attributes = Map.of();

    /** Explicitly selected event metadata of the originating execution. */
    @Builder.Default
    private Map<String, Object> eventMetaData = Map.of();

    /** Per-request switch copied from {@code AgentRuntimeParameters#isAllowOutsideWorkspace()}. */
    @Builder.Default
    private boolean allowOutsideWorkspace = false;

    /** Volatile per-request workspace controls (access tier, environment overrides). */
    private WorkspaceOptions workspaceOptions;

    /**
     * The MCP tools declared by this call's request, for a tool that must enumerate the callable
     * surface of its own run. The process-wide registry holds only the static layer.
     */
    private McpToolScope mcpToolScope;

    /**
     * The tool admission spec in force for this call's request: the static whitelist plus this
     * round's blacklist. Kernel tools ({@code search_tool}, {@code call_mcp_tool}, ...) read it to
     * filter what they report and to refuse what this run may not execute — checking
     * {@link ToolSpec#getToolList()} alone is wrong, since a read-only run keeps its write tools
     * there and only names them in the blacklist. {@code null} means the caller carried no spec,
     * which every consumer must read as "no per-round restriction known".
     */
    private ToolSpec toolSpec;

    public Map<String, Object> getEventMetaData() {
        return eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }

    /**
     * The MCP tools of this call's request, never {@code null}.
     *
     * <p>Named differently from the field on purpose: {@code @Builder} derives its setter from the
     * field, and a same-named method becomes a second candidate it can bind to instead.</p>
     */
    public McpToolScope requireMcpToolScope() {
        return mcpToolScope == null ? McpToolScope.EMPTY : mcpToolScope;
    }
}
