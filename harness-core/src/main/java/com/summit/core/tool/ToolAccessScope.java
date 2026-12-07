package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * What one tool call may do this round: the admission spec, the request's remote tools and the
 * workspace controls.
 *
 * <p><b>Why one object.</b> These three are one decision, not three settings: the admission that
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
 * <p>Whether a run may touch paths outside the workspace root is answered by
 * {@code WorkspaceOptions#getAccessMode()} alone. A separate out-of-workspace boolean used to sit
 * here; it was copied from the request down five layers and no policy ever read it, so it only
 * offered a second, silently wrong answer to the same question.</p>
 *
 * @param toolSpec         this round's whitelist plus blacklist; {@code null} means unrestricted
 * @param mcpToolScope     the remote tools of this call's request; {@code null} means none
 * @param workspaceOptions volatile per-request workspace controls (access tier, environment)
 */
public record ToolAccessScope(ToolSpec toolSpec,
                              McpToolScope mcpToolScope,
                              WorkspaceOptions workspaceOptions) {

    /** A call that carries no per-round restriction: no spec, no remote tools, no workspace controls. */
    public static final ToolAccessScope UNRESTRICTED =
            new ToolAccessScope(null, McpToolScope.EMPTY, null);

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
