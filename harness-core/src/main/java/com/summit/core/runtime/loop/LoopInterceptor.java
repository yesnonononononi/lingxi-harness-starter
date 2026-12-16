package com.summit.core.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.tool.ToolExecuteResult;

import java.util.List;

/**
 * Synchronous callbacks on the execution thread, driven by {@link LoopInterceptorProcessor} in
 * ascending {@link #order()}. Exceptions are contained by default; override {@link #catchErr()}
 * to propagate them. Runtime budgets are enforced by the loop, independently of this chain.
 */
public interface LoopInterceptor {
    LoopInterceptor NOOP = () -> 0;



    /**
     * intercept consequence. Lower numbers run earlier.
     */
    int order();

    /**
     * Whether the dispatcher logs a callback failure and continues with the remaining interceptors.
     * Run-end notifications remain best-effort even when this returns false.
     */
    default boolean catchErr() {
        return true;
    }

    /**
     * Append external input here, before context budget checks and model request construction.
     */
    default InterceptorResult onBeforeModelInvoke(LoopContext context) {
        return InterceptorResult.NONE;
    }

    default InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
        return InterceptorResult.NONE;
    }

    /**
     * Called after tool execution, before Promise/compaction reconciliation.
     */
    default InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
        return InterceptorResult.NONE;
    }

    default InterceptorResult onBeforeToolCall(LoopContext context) {
        return InterceptorResult.NONE;
    }

    /**
     * Called for a final round — a reply without tool calls, or a tool round whose tools asked to
     * finish — after its event, messages, token accounting and transcript have been recorded, but
     * before natural completion. This does not imply that an execution checkpoint has been
     * persisted.
     * The execution is still RUNNING. NONE allows completion; an explicit CONTINUE with next=false
     * starts another model round. Suspension/cancellation retain the committed round.
     * Do not commit the round again from this callback.
     */
    default InterceptorResult onBeforeComplete(LoopContext context) {
        return InterceptorResult.NONE;
    }

    /**
     * Always paired with an entered round, including failure/suspension; failures follow catchErr().
     * Applications may persist a checkpoint here; the runtime does not persist every round.
     * This runs before lifecycle state transitions and before the round context is cleared.
     * A propagated failure becomes suppressed when the round already has a primary failure.
     */
    default InterceptorResult onLoopEnd(LoopContext context) {
        return InterceptorResult.NONE;
    }

    default InterceptorResult onLoopStart(LoopContext context) {
        return InterceptorResult.NONE;
    }

    /**
     * Once on COMPLETED/CANCELLED/FAILED, never on SUSPENDED; exceptions are logged.
     */
    default InterceptorResult onRunEnd(Execution execution) {
        return InterceptorResult.NONE;
    }



}
