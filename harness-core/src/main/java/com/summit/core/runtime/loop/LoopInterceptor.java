package com.summit.core.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;

import java.util.List;

/**
 * Synchronous callbacks driven by {@link LoopInterceptorProcessor} in ascending {@link #order()}.
 * Exceptions are contained by default; override {@link #catchErr()} to propagate them. Runtime
 * budgets are enforced by the loop, independently of this chain.
 *
 * <p>This is the runtime's one interceptor chain: the loop phases of a round, the lifecycle of a
 * run, and the execution of each single tool call are all dispatched through it, so an interceptor
 * declares the phases it cares about and is registered once.</p>
 */
public interface LoopInterceptor {
    LoopInterceptor NOOP = () -> 0;

    /**
     * Order of an interceptor whose {@link #onAfterToolExecution} must observe the result every other
     * interceptor has finished with: the first to see a call run, the last to see its result. One
     * above {@link Integer#MIN_VALUE}, which the framework's control-signal guard takes so nothing
     * can be dispatched ahead of it.
     */
    int OUTERMOST = Integer.MIN_VALUE + 1;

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
     * Called after the round's whole batch of tool calls returned, before Promise/compaction
     * reconciliation. One {@link ToolExecution} of that batch is the scope of
     * {@link #onAfterToolExecution} instead.
     */
    default InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
        return InterceptorResult.NONE;
    }

    /**
     * Called when a round requests tool calls, before that round's whole batch runs. The scope is the
     * batch — one {@link ToolExecution} inside it is {@link #onBeforeToolExecution}.
     */
    default InterceptorResult onBeforeToolCall(LoopContext context) {
        return InterceptorResult.NONE;
    }

    /**
     * Runs before the executor of one {@link ToolExecution} is entered, once the call was admitted
     * and before its timeout starts. Runs on the thread that owns the call — the loop thread for a
     * serial call, a worker thread of a concurrent batch — so it may run off the loop thread.
     *
     * <p>Named after {@link ToolExecution} because that is its scope: one call's executor invocation,
     * not the round's batch, which {@link #onBeforeToolCall} covers.</p>
     *
     * @param call the call about to run
     * @return a result to refuse the call with: the executor, the call's timeout and the remaining
     *         interceptors of this phase are skipped, and the result is published as the call's
     *         {@code REJECTED} outcome. {@code null} admits the call.
     */
    default ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
        return null;
    }

    /**
     * Runs after the executor of one {@link ToolExecution} returned, in the reverse of the
     * {@link #order()} chain, on the same thread as {@link #onBeforeToolExecution}. What this hook
     * leaves in {@code result} is what the call publishes.
     *
     * @param call   the call that ran
     * @param result what the executor returned; {@code null} when it returned none
     */
    default void onAfterToolExecution(ToolExecution call, ToolExecuteResult result) {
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
