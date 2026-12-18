package com.summit.runtime.loop;

import com.summit.core.agent.CompactionState;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.compact.*;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.exception.MaxStepsExceededException;
import com.summit.core.runtime.loop.CheckPointResult;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.RuntimeBoundaryChecker;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.compact.DefaultContextPruner;
import com.summit.runtime.compact.DefaultModelCompacter;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;



/**
 * Per-execution runtime boundary checker.
 *
 * <p>Context-compaction responsibility split: this class only <b>judges the band</b>; the blocking
 * compaction itself is delegated to the matching {@link ContextCompacter} implementation. By the
 * time it returns, and before the main loop starts its next round, the session context is
 * ready.</p>
 *
 * <p>The band decision follows the state machine of the compaction design: under the window's
 * threshold nothing happens; at or above it summarization is attempted while it is still available;
 * once summarization is closed for the execution — it failed, no compact model is wired, its
 * attempt budget is spent while the context is still oversized — the local prune band takes over
 * whenever another checkpoint reaches the threshold. New tool groups can therefore be pruned
 * during long tasks even after an earlier fallback.</p>
 *
 * <p><b>The window is read on every checkpoint, never cached.</b> The request states the window and
 * an application may revise it while the run is in flight, so each {@code before} / {@code after}
 * reads the live value once and judges the whole checkpoint by that one snapshot. A revised window
 * that no longer matches the verdict latched on the execution opens a new trigger window through
 * {@link CompactionState#reconcile}.</p>
 *
 * <p>This class is the <b>single writer</b> of the summarize counters on
 * {@link Execution#getCompactionState()}: the attempt counter is incremented before the compact
 * model is called (a throwing call is an attempt too), reset only when the context is observed back
 * below the model threshold or when the window itself was revised, and the "summarization is closed"
 * latch, once set, is never cleared for the same window. Without that gate a failing compact model
 * would be retried at every checkpoint — twice per round, each attempt blocking for the full model
 * timeout.</p>
 */
@RequiredArgsConstructor
@Slf4j
@Builder
public class BoundaryChecker implements RuntimeBoundaryChecker {

    /** Loop budgets that are not part of the context window: iteration and streak limits. */
    private final AgentConfig agentConfig;
    private final Tokenizer tokenizer;
    private final ConversationManager conversationManager;
    /**
     * Local history pruning (prune band).
     */
    private final DefaultContextPruner contextPruner;
    /**
     * Model deep compaction (summarize band).
     */
    private final DefaultModelCompacter modelCompacter;
    private final ContextUsageReporter usage;
    private final ToolRegistry toolRegistry;


    @Override
    public CheckPointResult before(TokenUsageEntity baseLine, Execution execution) {
        checkModelAttempt(execution);
        ContextWindow window = reconcileWindow(execution);
        ImageWindowTrimmer.trim(execution, execution.imageWindow());
        baseLine.setTotalTokens(usageReporter().baseline(execution).getTotalTokens());
        compactIfNeeded(baseLine, execution, window, false);
        return CheckPointResult.continueWith();
    }

    @Override
    public void checkModelAttempt(Execution execution) {
        if (execution.getModelAttempts() >= effectiveMaxSteps(execution)) {
            throw new MaxStepsExceededException("loop exceeded maximum steps");
        }
    }

    @Override
    public CheckPointResult after(TokenUsageEntity baseLine, Execution execution) {
        ContextWindow window = reconcileWindow(execution);
        baseLine.setTotalTokens(usageReporter().baseline(execution).getTotalTokens());
        compactIfNeeded(baseLine, execution, window, false);
        return CheckPointResult.continueWith();
    }

    /**
     * Reads the window in force and opens a new trigger window when the request revised it since the
     * last verdict was latched.
     *
     * <p>The reconcile runs before any judgment of this checkpoint, so a context that a revised
     * window now judges oversized gets a summarize attempt instead of being left with pruning. The
     * state write is skipped when nothing changed, so an unchanged window costs no snapshot churn.</p>
     *
     * @param execution the execution being checked
     * @return the window this checkpoint judges by; never {@code null}
     */
    private ContextWindow reconcileWindow(Execution execution) {
        ContextWindow window = execution.contextWindow();
        CompactionState state = conversationManager.compactionState(execution);
        CompactionState reconciled = state.reconcile(window);
        if (reconciled != state) {
            execution.setCompactionState(reconciled);
            log.info("[context-compact] the request revised the context window, a new trigger window opens: "
                    + "window={}, executionId={}", window, execution.getId());
        }
        return window;
    }


    /**
     * Runs the band this checkpoint decided on.
     *
     * <p>A summarize attempt that leaves summarization closed — because it failed, or because it
     * spent the last attempt without getting under the threshold — hands the checkpoint over to the
     * prune band immediately: waiting for the next checkpoint would leave the oversized context in
     * place for another full model round.</p>
     */
    private void compactIfNeeded(TokenUsageEntity tokenUsageBaseLine, Execution execution,
                                 ContextWindow window, boolean reCalculate) {
        ContextSqueezeRequest request = shouldSqueezeContext(tokenUsageBaseLine, execution, window, reCalculate);
        switch (request.band()) {
            case NONE -> {
                return;
            }
            case SUMMARIZE -> {
                boolean summarized;
                do {
                    summarized = compactBySummary(tokenUsageBaseLine, execution, request, window);
                    // A usable summary may still exceed the next model request's hard input cap.
                } while (summarized && usageReporter().baseline(execution).getTotalTokens() > window.inputTokens());
                if (!summarized)
                    compactByPrune(execution, request, window);
            }
            case PRUNE -> compactByPrune(execution, request, window);
        }
    }

    /**
     * Decides the compaction band for this checkpoint using the window in force right now.
     *
     * <p>Summarization is attempted while it is still available and the attempt budget of the
     * window has room; once it is closed, local pruning handles each oversized checkpoint and
     * re-evaluates the latest user turn independently of the previously recorded stage. Pure
     * judgment: no state is written here.</p>
     *
     * @param tokenUsageBaseLine the volumes of the execution's context
     * @param execution          the execution being checked
     * @return the band to run; never {@code null}
     */
    public ContextSqueezeRequest shouldSqueezeContext(TokenUsageEntity tokenUsageBaseLine, Execution execution,
                                                      boolean reCalculate) {
        return shouldSqueezeContext(tokenUsageBaseLine, execution, execution.contextWindow(), reCalculate);
    }

    private ContextSqueezeRequest shouldSqueezeContext(TokenUsageEntity tokenUsageBaseLine, Execution execution,
                                                       ContextWindow window, boolean reCalculate) {
        double ratio;

        if (reCalculate) {
            ratio = usageReporter().rebuildBaseline(execution).getTotalTokens() / (double) window.inputTokens();
        } else {
            ratio = (tokenUsageBaseLine.getTotalTokens()) / (double) window.inputTokens();
        }
        if (ratio < window.compactionThreshold()) {
            return ContextSqueezeRequest.none(); // under the threshold: back in the safe zone
        }
        CompactionState state = conversationManager.compactionState(execution);
        boolean summarizeAvailable = !state.summaryUnavailable()
                && state.summaryAttempts() < window.summaryAttempts()
                && modelCompacter != null;
        if (summarizeAvailable) {
            return ContextSqueezeRequest.summarize();
        }
        return ContextSqueezeRequest.prune();
    }

    /**
     * Runs the summarize band under the attempt gate.
     *
     * <p>Every exit path leaves the execution's compaction state consistent: exactly one attempt is
     * counted before the model call, a rebuild that brings the context back under the threshold
     * opens a new trigger window, and any failure closes summarization for the rest of the
     * execution so no further checkpoint pays for the same failing call.</p>
     *
     * @return {@code true} when the checkpoint is done; {@code false} when summarization just became
     * unavailable and the prune band should take over in this same checkpoint
     */
    private boolean compactBySummary(TokenUsageEntity baseLine, Execution execution, ContextSqueezeRequest request,
                                     ContextWindow window) {
        CompactionState state = conversationManager.compactionState(execution);
        if (state.summaryUnavailable()) {
            log.info("[context-compact] summarization is closed for this execution, model compaction "
                    + "skipped: executionId={}", execution.getId());
            return false;
        }
        int attemptBudget = window.summaryAttempts();
        if (state.summaryAttempts() >= attemptBudget) {
            markSummarizationUnavailable(execution, window, "the summarize attempt budget (" + attemptBudget
                    + ") is spent and the context is still above the model threshold");
            return false;
        }
        if (modelCompacter == null) {
            log.warn("[context-compact] no model compacter is wired, the prune band takes over: executionId={}",
                    execution.getId());
            return false;
        }

        // Counted before the model call, so a call that throws is still an attempt.
        execution.setCompactionState(state.beforeSummaryAttempt(window));
        boolean compacted = false;
        try {
            compacted = modelCompacter.compact(new ContextCompactRequest(execution, request));
        } catch (RuntimeException e) {
            // The compacter reports its own failures, but an escaping one must still close the gate.
            log.warn("[context-compact] model compaction raised, summarization will be closed: executionId={}",
                    execution.getId(), e);
        }
        if (!compacted) {
            markSummarizationUnavailable(execution, window, "the summarize call failed or returned no usable summary");
            return false;
        }

        // Re-read the state: the rebuild just advanced the summary generation, and that write must
        // not be lost by overwriting it with the pre-call snapshot.
        CompactionState afterRebuild = conversationManager.compactionState(execution);

        ContextUsageMetric usageMetric = ContextUsageMetric.of(
                usageReporter().baseline(execution).getTotalTokens(), window.inputTokens());

        double ratio = usageMetric.ratio();

        if (ratio < window.compactionThreshold() && usageMetric.tokenCount() <= window.inputTokens()) {
            execution.setCompactionState(afterRebuild.summaryWindowReset());
            log.info("[context-compact] model compaction brought the context back under the threshold, "
                            + "attempts reset: ratio={}, attempts={}, executionId={}",
                    ratio, afterRebuild.summaryAttempts(), execution.getId());
            return true;
        }
        if (afterRebuild.summaryAttempts() >= attemptBudget) {
            markSummarizationUnavailable(execution, window, "the summarize attempt budget (" + attemptBudget
                    + ") is spent and the rebuilt context is still at ratio=" + ratio);
            return false;
        }
        log.info("[context-compact] further summarization is available: ratio={}, attempts={}/{}, executionId={}",
                ratio, afterRebuild.summaryAttempts(), attemptBudget, execution.getId());
        return true;
    }

    /**
     * Runs local pruning and lets an irreducible input-budget error terminate the execution.
     *
     * <p>The pruner validates the complete candidate before committing it. Swallowing that failure
     * would send an oversized context to the main model.</p>
     */
    private void compactByPrune(Execution execution, ContextSqueezeRequest request, ContextWindow window) {
        CompactionState state = conversationManager.compactionState(execution);

        if (!state.summaryUnavailable()) {
            markSummarizationUnavailable(execution, window,
                    "no compact model is configured or its attempt budget is exhausted");
        }

        if (contextPruner == null) {
            throw new IllegalStateException("Context pruning is required but no context pruner is configured");
        }

        contextPruner.compact(new ContextCompactRequest(execution, request));
    }

    /**
     * Closes summarization for the rest of this execution under the window that reached the verdict,
     * and reports it once.
     *
     * <p>The latch is execution-level on purpose: a compact model that is unreachable, unconfigured
     * or unable to shrink the context does not become healthy again inside the same run, and every
     * further attempt costs a full model timeout. Recording the window is what lets a later revision
     * of it by the application reopen the gate without a same-window retry loop.</p>
     */
    private void markSummarizationUnavailable(Execution execution, ContextWindow window, String reason) {
        execution.setCompactionState(conversationManager.compactionState(execution).summarizationUnavailable(window));
        log.warn("[context-compact] summarization closed for the rest of this execution ({}); later "
                + "checkpoints will not call the compact model: executionId={}", reason, execution.getId());
    }


    private ContextUsageReporter usageReporter() {
        return usage == null ? new ContextUsageReporter(tokenizer, null, 1,
                () -> toolRegistry) : usage;
    }

    /**
     * Max loop iterations for this execution. {@code Execution.maxSteps} is not
     * set by {@code Execution.create}, so fall back to the agent's configured
     * iteration budget; without any budget configured the loop is unbounded.
     */
    private int effectiveMaxSteps(Execution execution) {
        if (execution.getMaxSteps() > 0) {
            return execution.getMaxSteps();
        }
        Integer maxIterations = agentConfig.maxIterations();
        return maxIterations == null ? Integer.MAX_VALUE : Math.max(maxIterations, 1);
    }


}
