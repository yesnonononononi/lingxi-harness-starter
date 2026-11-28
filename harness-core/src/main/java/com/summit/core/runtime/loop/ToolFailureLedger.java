package com.summit.core.runtime.loop;

import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolExecuteResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Per-run tool failure bookkeeping and the stop criteria derived from it.
 *
 * <p>It only counts and judges: thresholds arrive as arguments, and what a warning means — how to
 * phrase it, whether to stop the run — is decided by the runtime. One instance is created per
 * {@code run}, so isolation between executions needs no cleanup.</p>
 *
 * <p>The two bands count differently because the way out of each failure differs:</p>
 * <ul>
 *   <li>{@link ToolCallStatus#FAILED} / {@link ToolCallStatus#TIMED_OUT} count per tool name, and
 *       only <b>that tool</b> succeeding resets it. A success from another tool must not reset the
 *       streak, or the model escapes any budget by interleaving one working call.</li>
 *   <li>{@link ToolCallStatus#REJECTED} is an execution-level problem — whitelist, permission,
 *       malformed arguments — that has nothing to do with which tool was named, so it accumulates
 *       per run. That is what catches a model that retries with a different target each time.</li>
 *   <li>{@link ToolCallStatus#CANCELLED} is user intent: it neither counts nor resets.</li>
 * </ul>
 *
 * <p>When one round has both a success and a failure for the same tool, the success wins: a round's
 * results come from one parallel batch, so "does this tool work" deserves a single deterministic
 * answer, and an unlucky batch must not turn into a trip.</p>
 */
public class ToolFailureLedger {

    /** The budget a warning or a stop belongs to. */
    public enum Band {
        /** Repeated ordinary failures of one tool. */
        ERROR,
        /** Calls refused by the framework or a policy. */
        REJECTED
    }

    /**
     * A threshold crossing worth telling the model about.
     *
     * @param band     the budget that crossed
     * @param toolName the tool that crossed it; for {@link Band#REJECTED} the last refused call
     * @param count    the streak or run total after this round
     */
    public record Warning(Band band, String toolName, int count) {
    }

    /** A tool whose consecutive failures reached the termination threshold. */
    public record Streak(String toolName, int count) {
    }

    private final Map<String, Integer> errorStreaks = new HashMap<>();
    private int rejectedCalls;

    /**
     * Records one round of tool results.
     *
     * <p>A band warns at most once per round: the warning is produced only by the round that carries
     * the count from below the threshold to at or above it, so parallel failures in one batch do not
     * repeat the same sentence — that would only burn tokens.</p>
     *
     * @param results      this round's results, may be {@code null}
     * @param errorWarn    warning threshold of the ERROR band
     * @param rejectedWarn warning threshold of the REJECTED band
     * @return the warnings produced by this round, empty when none crossed
     */
    public List<Warning> record(List<ToolExecuteResult> results, int errorWarn, int rejectedWarn) {
        if (results == null || results.isEmpty()) return List.of();

        Map<String, RoundTally> byTool = new LinkedHashMap<>();
        int rejectedThisRound = 0;
        String lastRejectedTool = null;
        for (ToolExecuteResult result : results) {
            if (result == null) continue;
            ToolCallStatus status = result.resolveStatus(ToolCallStatus.FAILED);
            String toolName = result.effectiveToolName();
            switch (status) {
                case CANCELLED, STARTED -> {
                    // User intent, or not a terminal outcome: nothing to charge to the tool.
                }
                case REJECTED -> {
                    rejectedThisRound++;
                    lastRejectedTool = toolName;
                }
                case COMPLETED, PROMISED -> byTool.computeIfAbsent(toolName, key -> new RoundTally()).succeeded = true;
                default -> byTool.computeIfAbsent(toolName, key -> new RoundTally()).failures++;
            }
        }

        List<Warning> warnings = new ArrayList<>();
        byTool.forEach((toolName, tally) -> {
            if (tally.succeeded) {
                errorStreaks.remove(toolName);
                return;
            }
            int before = errorStreaks.getOrDefault(toolName, 0);
            int after = before + tally.failures;
            errorStreaks.put(toolName, after);
            if (before < errorWarn && after >= errorWarn) {
                warnings.add(new Warning(Band.ERROR, toolName, after));
            }
        });

        if (rejectedThisRound > 0) {
            int before = rejectedCalls;
            rejectedCalls += rejectedThisRound;
            if (before < rejectedWarn && rejectedCalls >= rejectedWarn) {
                warnings.add(new Warning(Band.REJECTED, lastRejectedTool, rejectedCalls));
            }
        }
        return warnings;
    }

    /** Current consecutive failures of one tool. */
    public int errorStreak(String toolName) {
        return errorStreaks.getOrDefault(toolName, 0);
    }

    /** Refused calls accumulated in this run. */
    public int rejectedCalls() {
        return rejectedCalls;
    }

    /**
     * A tool bucket at or above the termination threshold; the largest one wins so the stop reason
     * names the tool that actually caused it.
     *
     * @param terminate ERROR band termination threshold
     */
    public Optional<Streak> exhaustedErrorStreak(int terminate) {
        return errorStreaks.entrySet().stream()
                .filter(entry -> entry.getValue() >= terminate)
                .max(Map.Entry.comparingByValue())
                .map(entry -> new Streak(entry.getKey(), entry.getValue()));
    }

    /**
     * Whether the REJECTED band reached its termination threshold.
     *
     * @param terminate REJECTED band termination threshold
     */
    public boolean rejectedReached(int terminate) {
        return rejectedCalls >= terminate;
    }

    /** This round's tally for one tool, applied to the ledger only when the round is closed. */
    private static final class RoundTally {
        private int failures;
        private boolean succeeded;
    }
}
