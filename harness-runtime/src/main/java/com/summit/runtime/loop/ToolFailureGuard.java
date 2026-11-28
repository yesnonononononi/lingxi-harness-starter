package com.summit.runtime.loop;

import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopResult;
import com.summit.core.runtime.loop.ToolFailureLedger;
import com.summit.core.runtime.loop.ToolFailureLedger.Band;
import com.summit.core.runtime.loop.ToolFailureLedger.Streak;
import com.summit.core.runtime.loop.ToolFailureLedger.Warning;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.runtime.agent.AgentConfig.ToolFailurePolicy;
import com.summit.runtime.agent.AgentConfig.ToolFailureTuning;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Stops a run that keeps calling a tool which cannot succeed, before it burns the rest of its
 * budget on the same wall.
 *
 * <p>Deliberately not a {@link com.summit.core.runtime.loop.LoopInterceptor}: that chain is an
 * application extension point which can be unregistered and whose failures are contained by
 * default, so it must not carry a budget guarantee. This guard sits inside the loop next to
 * {@link LoopBoundaryGuard} and is applied on every round.</p>
 *
 * <p>The guard holds no state: the counting belongs to the per-run
 * {@link ToolFailureLedger} reached through the loop context, and the thresholds belong to the
 * configured policy.</p>
 */
final class ToolFailureGuard {

    /** Marks the appended text so a reader — model or human — can tell it from tool output. */
    private static final String WARNING_PREFIX = "\n\n[runtime-warning] ";

    private final ToolFailurePolicy policy;

    ToolFailureGuard(ToolFailurePolicy policy) {
        this.policy = policy;
    }

    /**
     * Records this round's tool results and appends warnings to the offending output.
     *
     * <p>Called before the round is converted and committed, so a stop decision returned here must be
     * acted on only after the round has been appended: the model's last failed attempt stays in the
     * transcript the next run resumes from, and the tool call the events already announced keeps its
     * answer.</p>
     *
     * @return {@link LoopResult#continueLoop()} normally; a cancelled result when a band reached its
     * termination threshold
     */
    LoopResult afterTools(List<ToolExecuteResult> results, LoopContext loopContext) {
        ToolFailureLedger ledger = loopContext.getToolFailureLedger();
        ToolFailureTuning error = policy.error();
        ToolFailureTuning rejected = policy.rejected();

        for (Warning warning : ledger.record(results, error.warnThreshold(), rejected.warnThreshold())) {
            ToolExecuteResult target = targetOf(results, warning);
            if (target == null) continue;
            append(target, warningText(warning, error, rejected));
        }

        if (ledger.rejectedReached(rejected.terminateThreshold())) {
            ToolExecuteResult target = lastRejected(results);
            if (target != null) {
                append(target, "This run made " + ledger.rejectedCalls() + " refused tool calls, reaching the "
                        + "termination threshold (" + rejected.terminateThreshold() + "); the run is terminated.");
            }
            return LoopResult.cancelled("tool calls were refused " + ledger.rejectedCalls()
                    + " times in this run, reaching the termination threshold");
        }

        Optional<Streak> exhausted = ledger.exhaustedErrorStreak(error.terminateThreshold());
        if (exhausted.isPresent()) {
            Streak streak = exhausted.get();
            ToolExecuteResult target = lastError(results, streak.toolName());
            if (target != null) {
                append(target, "Tool '" + streak.toolName() + "' failed " + streak.count()
                        + " consecutive times, reaching the termination threshold ("
                        + error.terminateThreshold() + "); the run is terminated.");
            }
            return LoopResult.cancelled("tool '" + streak.toolName() + "' failed " + streak.count()
                    + " consecutive times, reaching the termination threshold");
        }

        return LoopResult.continueLoop();
    }

    /**
     * The result the warning is appended to: the round's own last failing call of that tool, so the
     * note sits next to the output it explains instead of arriving as a separate message.
     */
    private static ToolExecuteResult targetOf(List<ToolExecuteResult> results, Warning warning) {
        return warning.band() == Band.REJECTED
                ? lastRejected(results)
                : lastError(results, warning.toolName());
    }

    private static String warningText(Warning warning, ToolFailureTuning error, ToolFailureTuning rejected) {
        if (warning.band() == Band.REJECTED) {
            return "Tool calls were refused " + warning.count() + " times in this run. A refusal means this call "
                    + "cannot be made here; do not retry it or a variant of it. After "
                    + rejected.terminateThreshold() + " refusals the run is terminated.";
        }
        return "Tool '" + warning.toolName() + "' has failed " + warning.count()
                + " consecutive times. Change the call or take a different approach: after "
                + error.terminateThreshold() + " consecutive failures the run is terminated.";
    }

    private static ToolExecuteResult lastRejected(List<ToolExecuteResult> results) {
        return lastMatching(results, result -> statusOf(result) == ToolCallStatus.REJECTED);
    }

    private static ToolExecuteResult lastError(List<ToolExecuteResult> results, String toolName) {
        return lastMatching(results, result -> isError(statusOf(result))
                && toolName != null
                && toolName.equals(result.effectiveToolName()));
    }

    private static ToolExecuteResult lastMatching(List<ToolExecuteResult> results, Predicate<ToolExecuteResult> match) {
        if (results == null) return null;
        ToolExecuteResult found = null;
        for (ToolExecuteResult result : results) {
            if (result != null && match.test(result)) found = result;
        }
        return found;
    }

    private static boolean isError(ToolCallStatus status) {
        return status == ToolCallStatus.FAILED || status == ToolCallStatus.TIMED_OUT;
    }

    private static ToolCallStatus statusOf(ToolExecuteResult result) {
        return result.resolveStatus(ToolCallStatus.FAILED);
    }

    /**
     * Appends to the model-visible output only. The call status stays untouched on purpose: the
     * promise, compaction and commit decisions branch on it, and a warning must not rewrite them.
     */
    private static void append(ToolExecuteResult target, String text) {
        String output = target.getToolOutput() == null ? "" : target.getToolOutput();
        target.setToolOutput(output + WARNING_PREFIX + text);
    }
}
