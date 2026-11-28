package com.summit.runtime.tool;

import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutionPolicy;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * Enforces {@link WorkspaceAccessMode#READ_ONLY} before tool execution so callers can keep
 * {@code AgentRequest.toolList} stable for prefix caching while blocking non-read-only tools at runtime.
 *
 * <p>The rule itself lives on {@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}: the
 * lookup ({@code search_tool}) asks the same question, and a tool the model was shown must be a tool
 * this policy admits.</p>
 */
public class WorkspaceAccessToolPolicy implements ToolExecutionPolicy {
    @Override
    public ToolExecuteResult beforeExecution(ToolExecution execution) {
        ToolDefinition<?> tool = execution.getToolDefinition();
        WorkspaceOptions options = execution.requireAccessScope().workspaceOptions();
        WorkspaceAccessMode accessMode = options == null ? null : options.getAccessMode();
        if (tool == null || tool.executableUnderWorkspace(accessMode)) {
            return null;
        }
        return ToolExecuteResult.err(
                "Tool '" + tool.name() + "' is not allowed in READ_ONLY workspace access mode");
    }
}
