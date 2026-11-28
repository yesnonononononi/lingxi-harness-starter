package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * What one tool call may do this round: the admission spec, the request's remote tools, the
 * workspace controls and the out-of-workspace switch.
 *
 * <p><b>Why one object.</b> These four are one decision, not four settings: the admission that
 * produced {@link #toolSpec} is the same one that filled {@link #mcpToolScope} and picked the
 * workspace access mode. As sibling fields on {@link ToolExecution} every consumer had to
 * reassemble that decision, each new capability cost three edits (field, builder, manager) and the
 * null handling drifted — {@code mcpToolScope} had a non-null accessor while {@code toolSpec} was a
 * bare getter, so two consumers wrote two different null checks for the same question.</p>
 *
 * <p>{@code null} in any component means "the caller knew nothing about it", which is how the
 * request-level {@link ToolSpec} already means "no per-round restriction". Consumers ask through
 * {@link ToolExecution#requireAccessScope()} and then {@link #requireMcpToolScope()}, so neither
 * the missing scope nor the missing spec turns into a scattered null check.</p>
 *
 * @param toolSpec              this round's whitelist plus blacklist; {@code null} means unrestricted
 * @param mcpToolScope          the remote tools of this call's request; {@code null} means none
 * @param workspaceOptions      volatile per-request workspace controls (access tier, environment)
 * @param allowOutsideWorkspace per-request switch copied from {@code AgentRuntimeParameters}
 */
public record ToolAccessScope(ToolSpec toolSpec,
                              McpToolScope mcpToolScope,
                              WorkspaceOptions workspaceOptions,
                              boolean allowOutsideWorkspace) {

    /** A call that carries no per-round restriction: no spec, no remote tools, no workspace controls. */
    public static final ToolAccessScope UNRESTRICTED =
            new ToolAccessScope(null, McpToolScope.EMPTY, null, false);

    /**
     * The MCP tools of this call's request, never {@code null}.
     *
     * <p>Named differently from the component on purpose: {@code @Builder} derives its setter from
     * the component, and a same-named method becomes a second candidate it can bind to instead.</p>
     */
    public McpToolScope requireMcpToolScope() {
        return mcpToolScope == null ? McpToolScope.EMPTY : mcpToolScope;
    }
}
