package com.summit.core.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;

import java.util.List;

/**
 * Dispatcher of the interceptor chain: one method per {@link LoopInterceptor} phase.
 *
 * <p>Loop phases stop at the first result that stops delegation; the per-call tool phases refuse on
 * the first non-null result and rewrite in reverse order.</p>
 */
public interface LoopInterceptorProcessor {
    InterceptorResult NONE = InterceptorResult.NONE;

    default InterceptorResult onBeforeModelInvoke(LoopContext context) {
        return NONE;
    }

    default InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
        return NONE;
    }

    /**
     * Called after tool execution, before Promise/compaction reconciliation.
     */
    default InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
        return NONE;
    }

    default InterceptorResult onBeforeToolCall(LoopContext context) {
        return NONE;
    }

    /** @see LoopInterceptor#onBeforeToolExecution(ToolExecution) */
    default ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
        return null;
    }

    /** @see LoopInterceptor#onAfterToolExecution(ToolExecution, ToolExecuteResult) */
    default void onAfterToolExecution(ToolExecution call, ToolExecuteResult result) {
    }

    /** @see LoopInterceptor#onBeforeComplete(LoopContext) */
    default InterceptorResult onBeforeComplete(LoopContext context) {
        return NONE;
    }

    /**
     * Always paired with an entered round, including failure/suspension.
     * A propagated failure becomes suppressed when the round already has a primary failure.
     */
    default InterceptorResult onLoopEnd(LoopContext context) {
        return NONE;
    }

    default InterceptorResult onLoopStart(LoopContext context) {
        return NONE;
    }

    /**
     * Once on COMPLETED/CANCELLED/FAILED, never on SUSPENDED; exceptions are logged.
     */
    default InterceptorResult onRunEnd(Execution execution) {
        return NONE;
    }
}
