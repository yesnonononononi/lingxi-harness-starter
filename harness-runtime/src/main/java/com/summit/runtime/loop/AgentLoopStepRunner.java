package com.summit.runtime.loop;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.AgentRuntimeParameters;
import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.AgentMessageEvent;
import com.summit.core.conversation.event.ContextUpdateEvent;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.runtime.loop.*;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolResultType;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.model.ModelRequestFactory;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * Runs complete model/tool rounds until the model finishes or a cooperative control boundary stops
 * the execution. A suspended execution deliberately discards an uncommitted round and starts with a
 * fresh model request when it is resumed.
 * <p>
 * The runner itself is stateless. Everything that belongs to a single {@link #run} call lives in
 * the private {@link Run} object, so one runner instance can serve many executions.
 */
public class AgentLoopStepRunner {

    private final RuntimeContext context;
    private final ModelRequestFactory modelRequests;
    private final LoopBoundaryGuard boundaryGuard;
    private final ToolFailureGuard failureGuard;
    private final ToolImageInjection toolImageInjection;
    private final ContextUsageReporter usage;

    public AgentLoopStepRunner(RuntimeContext context) {
        this.context = context;
        this.modelRequests = new ModelRequestFactory(context);
        this.toolImageInjection = new ToolImageInjection(context.getImageWindow(), context.modelVisionSupported());
        this.usage = context.getUsage() == null
                ? new ContextUsageReporter(context.getTokenizer(), 0, null, 1,
                        () -> context.getToolExecutionManager() == null ? null
                                : context.getToolExecutionManager().toolRegistry()) : context.getUsage();
        this.boundaryGuard = new LoopBoundaryGuard(context.getRuntimeBoundaryChecker(), usage);
        this.failureGuard = new ToolFailureGuard(context.getToolFailurePolicy());
    }

    public LoopResult run(Execution execution, ExecutionControlSignal control) throws Exception {
        return new Run(execution, control).execute();
    }

    // ---------------------------------------------------------------------------------------
    // Round outcome
    // ---------------------------------------------------------------------------------------

    /**
     * What a single round tells the loop: stop with a result, or go around again. A round that
     * went around again after a compaction is distinguished so the loop can bound the streak.
     */
    private record RoundOutcome(LoopResult result, boolean compacted) {

        static final RoundOutcome NEXT = new RoundOutcome(LoopResult.continueLoop(), false);
        static final RoundOutcome COMPACTED = new RoundOutcome(LoopResult.continueLoop(), true);

        static RoundOutcome resolveResult(LoopResult result) {
            return result.shouldContinue() ? NEXT : new RoundOutcome(result, false);
        }

        boolean isFinal() {
            return !result.shouldContinue();
        }
    }

    // ---------------------------------------------------------------------------------------
    // One execution's worth of loop state
    // ---------------------------------------------------------------------------------------

    private final class Run {

        private final Execution execution;
        private final ExecutionControlSignal control;
        private final LoopMessages messages;
        private final LoopInterceptorProcessor interceptor;
        private final LoopContext loopContext;
        private int consecutiveCompactRounds;
        private Supplier<RoundContextDelta> roundDeltaProvider;
        private final TokenUsageEntity tokenUsageBaseLine;

        private Run(Execution execution, ExecutionControlSignal control) {
            this.execution = execution;
            this.control = control;
            this.messages = LoopMessages.builder().execution(execution).build();
            this.tokenUsageBaseLine = usage.baseline(execution);
            this.interceptor = context.getLoopInterceptorProcessor();
            this.loopContext = LoopContext.builder()
                    .loopMessages(messages)
                    .signal(control)
                    .consecutiveCompactTurns(() -> consecutiveCompactRounds)
                    .roundContextDelta(() -> roundDeltaProvider == null ? null : roundDeltaProvider.get())
                    .compactSummaryApplier(context.getCompactSummaryApplier())
                    .appendMessage(appended -> appended.forEach(m -> context.getConversationManager().appendMessage(execution, m)))
                    .build();
        }

        LoopResult execute() throws Exception {
            while (true) {
                RoundOutcome outcome;
                try (LoopRoundScope ignored = new LoopRoundScope(interceptor, loopContext,
                        // The scope hands its per-round delta to the field the context reads.
                        provider -> this.roundDeltaProvider = provider)) {
                    outcome = runRound();
                } finally {
                    // onLoopEnd observes the current round; every exit, including compaction's
                    // continue, clears it before the next round can reuse this context.
                    messages.clear();
                }

                if (outcome.isFinal()) return outcome.result();

                if (outcome.compacted() && consecutiveCompactRounds >= maxConsecutiveCompactions()) {
                    return LoopResult.cancelled("too many consecutive context compactions");
                }
            }
        }

        // -----------------------------------------------------------------------------------
        // A round: before model -> model -> (no tools | tools -> promise | compaction | commit)
        // -----------------------------------------------------------------------------------

        private RoundOutcome runRound() throws Exception {
            LoopResult halt = beforeModel();
            if (!halt.shouldContinue()) return RoundOutcome.resolveResult(halt);

            ChatResponseEntity response;
            try {
                response = invokeModel();
            } catch (ExecutionInterruptedException e) {
                return RoundOutcome.resolveResult(toLoopResult(e));
            }
            AiMessageEntity aiMessage = response.getAiMessageEntity();
            messages.response(response);

            halt = interceptor.onAfterModelInvoke(loopContext, response).loopResult();
            if (!halt.shouldContinue()) return RoundOutcome.resolveResult(halt);

            publishAiMessage(response);


            if (hasNoToolCall(aiMessage)) return RoundOutcome.resolveResult(completeWithoutToolCalls());

            halt = interceptor.onBeforeToolCall(loopContext).loopResult();
            if (!halt.shouldContinue()) return RoundOutcome.resolveResult(halt);

            List<ToolExecuteResult> toolResults = executeTools(aiMessage, response.getResponseId(), control);

            // Counting and output rewriting run before the round is converted, so the model and the
            // transcript see the same text. The stop decision is acted on after the commit below:
            // the round the events already announced must keep its messages.
            LoopResult stop = failureGuard.afterTools(toolResults, loopContext);

            messages.toolResults(toolResults);

            halt = interceptor.onAfterToolCall(loopContext, toolResults).loopResult();
            if (!halt.shouldContinue()) return RoundOutcome.resolveResult(halt);

            // A finish round ends the run here: completion is terminal, while a promise only pauses.
            if (hasFinish(toolResults)) return RoundOutcome.resolveResult(complete(this::commitToolRound, stop));

            if (hasPromise(toolResults)) return RoundOutcome.resolveResult(suspendForPromise());

            if (applyCompaction()) {
                reportCompletedRound();
                consecutiveCompactRounds++;
                return RoundOutcome.COMPACTED;
            }

            commitToolRound();
            consecutiveCompactRounds = 0;

            halt = boundaryGuard.afterTools(tokenUsageBaseLine,messages,execution, control);
            if (!halt.shouldContinue()) return RoundOutcome.resolveResult(halt);

            reportCompletedRound();
            return RoundOutcome.resolveResult(stop);
        }

        /**
         * External input callbacks run before budget checks so the model sees only validated input.
         */
        private LoopResult beforeModel() {
            LoopResult halt = interceptor.onLoopStart(loopContext).loopResult();
            if (!halt.shouldContinue()) return halt;

            halt = interceptor.onBeforeModelInvoke(loopContext).loopResult();
            if (!halt.shouldContinue()) return halt;

            // External input must be present before compaction and budget checks run.
            return boundaryGuard.beforeModel(tokenUsageBaseLine,execution, control);
        }

        /**
         * Commit before the completion decision so an explicit continuation retains this reply.
         */
        private LoopResult completeWithoutToolCalls() {
            return complete(this::appendMessages, null);
        }

        /**
         * Commits the final round and makes the completion decision: a guard stop that already ends
         * the run wins, then a control request, then the {@code onBeforeComplete} hook — which may
         * suspend or start another round instead of completing.
         *
         * @param commit    what the final round is written into the transcript with
         * @param guardStop a loop result that already terminates this round, or {@code null} when none
         */
        private LoopResult complete(Runnable commit, @Nullable LoopResult guardStop) {
            commit.run();
            consecutiveCompactRounds = 0;
            reportCompletedRound();

            if (guardStop != null && !guardStop.shouldContinue()) return guardStop;

            LoopResult requested = resolveControlResult(control);
            if (requested != null) return requested;

            InterceptorResult beforeComplete = interceptor.onBeforeComplete(loopContext);

            // Re-checked on purpose: a control request raised while the interceptor ran still wins.
            requested = resolveControlResult(control);
            if (requested != null) return requested;

            return beforeComplete.next() ? LoopResult.completed() : beforeComplete.loopResult();
        }

        /**
         * A tool asked to suspend: commit the round, then suspend. Only a pending cancellation overrides that.
         */
        private LoopResult suspendForPromise() {
            commitToolRound();
            consecutiveCompactRounds = 0;
            reportCompletedRound();

            LoopResult requested = resolveControlResult(control);
            if (requested != null && requested.status() == LoopResult.Status.CANCELLED) return requested;

            return LoopResult.suspended("tool result requested execution suspension");
        }

        // -----------------------------------------------------------------------------------
        // Model
        // -----------------------------------------------------------------------------------

        private @NonNull ChatResponseEntity invokeModel() throws Exception {
            ModelInvocationUsage invocationUsage = new ModelInvocationUsage();
            ChatResponseEntity response = null;
            try {
                response = context.getInvoker().invoke(modelRequests.buildAttempts(execution,
                        execution.getAgentRequest().toolSpecOrDefault().getToolList(), control, invocationUsage));
                return response;
            } catch (Exception e) {
                // A control request reached the streaming handler while the model was still producing
                // output. The streaming invoker waits on a CompletableFuture, and CompletableFuture.join()
                // wraps whatever completed the future in a CompletionException. Unwrap it so the control
                // flow signal is recognized instead of being reported as an execution failure.
                ExecutionInterruptedException interrupted = findInterrupted(e);
                if (interrupted != null) throw interrupted;
                throw e;
            } finally {
                // Usage is incurred even if invocation fails or the round is never committed.
                execution.getTokenUsage().add(invocationUsage.finish());
                // Timing rides the same rule: a completed attempt counts even if the round is later
                // discarded by suspend/cancel. A failed attempt (no response) contributes nothing.
                if (response != null) execution.recordModelMetrics(response.getMetrics());
            }
        }

        private void publishAiMessage(ChatResponseEntity response) {
            context.getAgentEventPublisher().onAiMessage(new AgentMessageEvent(
                    response,
                    execution.getId(),
                    response.getResponseId(),
                    execution.eventMetaData()
            ));
        }

        // -----------------------------------------------------------------------------------
        // Tools
        // -----------------------------------------------------------------------------------

        private List<ToolExecuteResult> executeTools(@NonNull AiMessageEntity aiMessage, String responseId, ExecutionControlSignal signal) {
            AgentRequest request = execution.getAgentRequest();
            AgentRuntimeParameters params = request.runtimeParametersOrDefault();

            return context.getToolExecutionManager().execute(
                    ToolExecuteCommand.builder()
                            .executionId(execution.getId())
                            .workspace(context.getWorkspace())
                            .attributes(params.getAttributes())
                            .eventMetaData(params.getEventMetaData())
                            .responseId(responseId)
                            .requests(aiMessage.getToolCalls())
                            .toolSpec(request.toolSpecOrDefault())
                            .mcpToolScope(context.getMcpToolScope())
                            .skillConfig(request.getSkillConfig())
                            .workspaceOptions(request.getWorkspaceOptions())
                            .signal(signal)
                            .build()
            );
        }

        // -----------------------------------------------------------------------------------
        // Compaction
        // -----------------------------------------------------------------------------------

        /**
         * Mixed batches keep all results; only a dedicated successful compact round replaces context.
         * The rebuilt context is what must survive the round: the compacted view is kept as the live
         * context while the compact round itself is appended only to the transcript, so the model is
         * served the summary instead of the history it replaces.
         */
        private boolean applyCompaction() {
            List<ToolExecuteResult> results = messages.getToolExecuteResults();
            if (results == null || results.size() != 1) return false;
            if (messages.getResponse().getAiMessageEntity().getToolCalls().size() != 1) return false;

            ToolExecuteResult result = results.getFirst();
            if (!result.isSuccess() || result.getToolResultType() != ToolResultType.CONTEXT_COMPACT)
                return false;

            boolean applied = loopContext.getCompactSummaryApplier().apply(result.getToolOutput(), execution);
            if (!applied) return false;

            appendCompactRoundToTranscriptOnly();
            publishCompactionCompleted();
            return true;
        }

        /**
         * Records the compact round in the transcript and accounting only: it must not stay in the
         * model context, so the rebuilt view is restored afterward.
         */
        private void appendCompactRoundToTranscriptOnly() {
            List<Message> compacted = execution.getMessages();
            execution.setMessages(new ArrayList<>(compacted));
            try {
                appendMessages();
            } finally {
                execution.setMessages(compacted);
            }
        }

        private void publishCompactionCompleted() {
            usage.publish(execution,
                    ContextUpdateEvent.Phase.SQUEEZE_COMPLETED, "Tool compaction completed");
        }

        // -----------------------------------------------------------------------------------
        // Persistence / accounting
        // -----------------------------------------------------------------------------------

        private void appendMessages() {
            context.getConversationManager().addMessage(messages);
        }

        /**
         * Commits a round that owns tool results and delivers the images they carry.
         *
         * <p>The only two callers are the ordinary tool round and the promise round: a reply without
         * tool calls has nothing to deliver, and the compact round is recorded to the transcript only
         * — it swaps the message list out from under any append made here.</p>
         */
        private void commitToolRound() {
            appendMessages();
            toolImageInjection.inject(execution, messages.getToolExecuteResults(), context.getConversationManager());
        }

        private void reportCompletedRound() {
            if (context.getUsage() != null) context.getUsage().afterRound(execution);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Stateless helpers
    // ---------------------------------------------------------------------------------------

    private static @Nullable LoopResult resolveControlResult(@NonNull ExecutionControlSignal control) {
        if (control.isCancelRequired()) {
            return LoopResult.cancelled("execution cancellation requested");
        }
        if (control.isSuspendRequired()) {
            return LoopResult.suspended("execution suspension requested");
        }
        return null;
    }

    private static LoopResult toLoopResult(ExecutionInterruptedException e) {
        return e.kind() == ExecutionInterruptedException.Kind.CANCEL
                ? LoopResult.cancelled(e.getMessage())
                : LoopResult.suspended(e.getMessage());
    }

    /**
     * Walks the cause chain looking for the control-flow signal raised by the streaming handler,
     * hiding the wrapper types added by {@link java.util.concurrent.CompletableFuture}. The walk
     * stops as soon as an unrelated exception shows up, so a genuine model failure keeps its own
     * identity and is still reported as a failure.
     */
    private static @Nullable ExecutionInterruptedException findInterrupted(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ExecutionInterruptedException interrupted) return interrupted;
            if (!isTransparentWrapper(cause)) return null;
        }
        return null;
    }

    private static boolean isTransparentWrapper(Throwable cause) {
        return cause instanceof CompletionException
                || cause instanceof ExecutionException
                || cause.getClass() == RuntimeException.class;
    }

    private static boolean hasNoToolCall(@NonNull AiMessageEntity response) {
        List<ToolCallRequest> toolCalls = response.getToolCalls();
        return toolCalls == null || toolCalls.isEmpty();
    }

    private static boolean hasPromise(List<ToolExecuteResult> toolResults) {
        return toolResults != null && toolResults.stream()
                .anyMatch(result -> result != null && result.isPromise());
    }

    private static boolean hasFinish(List<ToolExecuteResult> toolResults) {
        return toolResults != null && toolResults.stream()
                .anyMatch(result -> result != null && result.isFinish());
    }

    /**
     * Consecutive compaction rounds this run tolerates: the configured budget when the context
     * carries one, the runtime default otherwise. A context built outside Spring has no opinion, and
     * the loop must still bound the run rather than compact forever.
     */
    private int maxConsecutiveCompactions() {
        Integer configured = context.getMaxConsecutiveCompactions();
        return configured == null ? AgentConfig.DEFAULT_MAX_CONSECUTIVE_COMPACTIONS : configured;
    }
}
