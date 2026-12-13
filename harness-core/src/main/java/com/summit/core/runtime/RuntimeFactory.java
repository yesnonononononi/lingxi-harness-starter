package com.summit.core.runtime;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.ModelInvoker;
import com.summit.core.runtime.workspace.Workspace;

/** Builds the runtime of one conversation round with the chat invoker it drives. */
public interface RuntimeFactory {

    ExecutionRuntime createRuntime(ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker,
                                   Workspace workspace, McpToolScope mcpToolScope);

    /** Backwards-compatible form: a runtime without request-level MCP tools. */
    default ExecutionRuntime createRuntime(ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker,
                                           Workspace workspace) {
        return createRuntime(invoker, workspace, McpToolScope.EMPTY);
    }

    /**
     * Form that also carries the vision capability of the selected model.
     *
     * <p>Defaulted to the three-argument form so an existing implementation keeps working and simply
     * loses the capability (which reads as "supported" downstream) instead of failing to compile.</p>
     *
     * @param supportsVision whether the model of this request accepts image input; {@code null} means
     *                       unstated and reads as supported
     */
    default ExecutionRuntime createRuntime(ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker,
                                           Workspace workspace, McpToolScope mcpToolScope,
                                          Boolean supportsVision) {
        return createRuntime(invoker, workspace, mcpToolScope);
    }
}
