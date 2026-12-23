package com.summit.runtime.agent;

import lombok.Builder;

/**
 * Runtime loop budgets and tool-failure policy: the consecutive-compaction streak and
 * repeated-failure thresholds.
 *
 * <p>The model-round budget is deliberately absent: {@code AgentRequest.maxSteps} states how many
 * rounds a run may take, and {@code Execution} carries it for the life of that run. The context
 * window is absent for the same reason: an execution's input budget, compaction threshold, summarize
 * attempts and image window are stated by each request on
 * {@link com.summit.core.agent.ContextSpec} — the window belongs to one execution and may be revised
 * while it runs — while what remains here is fixed for the whole process: how many compaction rounds
 * may run back to back, and how much repeated tool failure is still worth another round.</p>
 */
@Builder
public record AgentConfig(
        Integer maxConsecutiveCompactions,
        ToolFailurePolicy toolFailurePolicy
) {
    public static final int DEFAULT_MAX_CONSECUTIVE_COMPACTIONS = 3;

    public AgentConfig {
        maxConsecutiveCompactions = maxConsecutiveCompactions == null
                ? DEFAULT_MAX_CONSECUTIVE_COMPACTIONS : maxConsecutiveCompactions;
        toolFailurePolicy = toolFailurePolicy == null ? ToolFailurePolicy.DEFAULT : toolFailurePolicy;

        if (maxConsecutiveCompactions <= 0) {
            throw new IllegalArgumentException("Runtime budgets must be positive");
        }
    }

    /**
     * Budgets that stop a run which keeps calling a tool that cannot succeed.
     *
     * <p>Two bands because the way out of a failure differs: an ordinary error is fixed by changing
     * the call, while a refusal is an execution-level verdict that retrying cannot fix. They keep
     * separate ledgers — errors per tool name, refusals per run — but start from one water level, so
     * how much repeated failure is still worth another round is answered once instead of per band.</p>
     */
    public record ToolFailurePolicy(ToolFailureTuning error, ToolFailureTuning rejected) {

        /**
         * The water level both bands start from: warn at 15, stop at 18.
         *
         * <p>One constant rather than two literals because the number answers the same question for
         * both bands — how much repeated failure is still worth another round — while what it counts
         * differs, and that difference belongs to the ledger, not to the budget.</p>
         */
        public static final ToolFailureTuning DEFAULT_TUNING = new ToolFailureTuning(15, 18);

        public static final ToolFailurePolicy DEFAULT = new ToolFailurePolicy(null, null);

        public ToolFailurePolicy {
            error = error == null ? DEFAULT_TUNING : error;
            rejected = rejected == null ? DEFAULT_TUNING : rejected;
        }
    }

    /**
     * One band: tell the model at {@code warnThreshold}, stop the run at {@code terminateThreshold}.
     *
     * <p>Both numbers are configured rather than constant, for the same reason the compaction budget
     * is: what counts as "too many retries" is a product decision, and the loop must not hard-code
     * it. Termination is strictly above the warning so the warning always has room to work. What the
     * number counts is the band's business — a tool's consecutive failures for the error band, the
     * run's refused calls for the rejected band.</p>
     */
    public record ToolFailureTuning(int warnThreshold, int terminateThreshold) {
        public ToolFailureTuning {
            if (warnThreshold <= 0 || terminateThreshold <= warnThreshold) {
                throw new IllegalArgumentException("Tool failure thresholds require 0 < warnThreshold < "
                        + "terminateThreshold: " + warnThreshold + "/" + terminateThreshold);
            }
        }
    }
}
