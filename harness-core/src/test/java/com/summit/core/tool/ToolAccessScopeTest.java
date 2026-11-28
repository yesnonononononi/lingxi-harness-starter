package com.summit.core.tool;

import com.summit.core.mcp.McpToolScope;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Guards the one service {@link ToolExecution} performs on its capabilities: normalising "the caller
 * carried none of it" into {@link ToolAccessScope#UNRESTRICTED}.
 *
 * <p>That single normalisation is the whole point of the field — it is what stops every consumer
 * from writing its own null check (and, in the read-only prompt gates, from reading a missing scope
 * as a missing restriction and then asking the {@code toolList} directly).</p>
 */
class ToolAccessScopeTest {

    @Test
    void anExecutionWithoutAScopeReportsNoRestrictionRatherThanNull() {
        ToolExecution execution = ToolExecution.builder().id("call").executionId("execution").build();

        assertSame(ToolAccessScope.UNRESTRICTED, execution.requireAccessScope());
        assertSame(McpToolScope.EMPTY, execution.requireAccessScope().requireMcpToolScope());
        assertNull(execution.requireAccessScope().toolSpec(), "no spec is 'no per-round restriction', not an empty spec");
        assertFalse(execution.requireAccessScope().allowOutsideWorkspace());
    }

    @Test
    void aScopeWhoseCallerKnewNoRemoteToolsStillAnswersWithAnEmptyScope() {
        ToolExecution execution = ToolExecution.builder()
                .accessScope(new ToolAccessScope(null, null, null, true))
                .build();

        assertSame(McpToolScope.EMPTY, execution.requireAccessScope().requireMcpToolScope());
        assertFalse(execution.requireAccessScope().requireMcpToolScope().getTools().iterator().hasNext());
    }

    @Test
    void everyComponentOfTheScopeTravelsTogether() {
        WorkspaceOptions options = WorkspaceOptions.builder().accessMode(WorkspaceAccessMode.READ_ONLY).build();
        McpToolScope scope = McpToolScope.EMPTY;
        ToolAccessScope access = new ToolAccessScope(null, scope, options, false);

        ToolExecution execution = ToolExecution.builder().accessScope(access).build();

        assertSame(access, execution.requireAccessScope());
        assertEquals(WorkspaceAccessMode.READ_ONLY, execution.requireAccessScope().workspaceOptions().getAccessMode());
    }
}
