package com.summit.runtime.tool;

import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;

/**
 * Enforces {@link WorkspaceAccessMode#READ_ONLY} before tool execution so callers can keep
 * {@code AgentRequest.toolList} stable for prefix caching while blocking non-read-only tools at runtime.
 *
 * <p>The rule itself lives on {@link ToolDefinition#executableUnderWorkspace(WorkspaceAccessMode)}: the
 * lookup ({@code search_tool}) asks the same question, and a tool the model was shown must be a tool
 * this interceptor admits.</p>
 */
public class WorkspaceAccessInterceptor implements LoopInterceptor {

    /**
     * Answered before any interceptor that spends the user's attention, right after the argument
     * contract.
     *
     * <p>Refusing a tool the access mode never allows is not a decision to delegate: running this
     * after an approval interceptor meant a READ_ONLY call to a mutating tool raised its approval card
     * first, and the user could approve something the mode forbids outright. The argument contract
     * runs ahead of it because that check is purely syntactic and needs no scope lookup; the rest of
     * the chain only decides what to ask the model or the user, which a refusal here makes moot.</p>
     */
    @Override
    public int order() {
        return OUTERMOST + 2;
    }

    @Override
    public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
        ToolDefinition<?> tool = call.getToolDefinition();
        WorkspaceOptions options = call.requireAccessScope().workspaceOptions();
        WorkspaceAccessMode accessMode = options == null ? null : options.getAccessMode();
        if (tool == null || tool.executableUnderWorkspace(accessMode)) {
            return null;
        }
        return ToolExecuteResult.err(
                "Tool '" + tool.name() + "' is not allowed in READ_ONLY workspace access mode");
    }
}
