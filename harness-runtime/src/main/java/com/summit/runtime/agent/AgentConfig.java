package com.summit.runtime.agent;

import lombok.Builder;

/** Runtime input budget, loop limits, model-summary policy and tool failure budgets. */
@Builder
public record AgentConfig(
        ProgressiveSqueezePolicy squeezeThreshold,
        Integer maxTokens,
        Integer maxIterations,
        Integer maxConsecutiveCompactions,
        Integer maxSummaryAttempts,
        ImageWindow imageWindow,
        ToolFailurePolicy toolFailurePolicy
) {
    public static final int DEFAULT_MAX_CONSECUTIVE_COMPACTIONS = 3;

    public AgentConfig(ProgressiveSqueezePolicy squeezeThreshold, Integer maxTokens, Integer maxIterations,
                       Integer maxConsecutiveCompactions, Integer maxSummaryAttempts) {
        this(squeezeThreshold, maxTokens, maxIterations, maxConsecutiveCompactions, maxSummaryAttempts, null, null);
    }

    public AgentConfig {
        maxTokens = maxTokens == null ? 1_024_000 : maxTokens;
        maxIterations = maxIterations == null ? 500 : maxIterations;
        maxConsecutiveCompactions = maxConsecutiveCompactions == null
                ? DEFAULT_MAX_CONSECUTIVE_COMPACTIONS : maxConsecutiveCompactions;
        imageWindow = imageWindow == null ? new ImageWindow(null, null) : imageWindow;
        toolFailurePolicy = toolFailurePolicy == null ? ToolFailurePolicy.DEFAULT : toolFailurePolicy;

        if (maxTokens <= 0 || maxIterations <= 0 || maxConsecutiveCompactions <= 0) {
            throw new IllegalArgumentException("Runtime budgets must be positive");
        }

        if (maxSummaryAttempts != null && maxSummaryAttempts <= 0) {
            throw new IllegalArgumentException("maxSummaryAttempts must be positive when configured: "
                    + maxSummaryAttempts);
        }
    }

    /** Null deliberately means one attempt; applications choose whether another attempt is allowed. */
    public int summaryAttemptBudget() {
        return maxSummaryAttempts == null ? 1 : maxSummaryAttempts;
    }

    /** Both compaction bands must bring the context below this trigger. */
    public double compactionThreshold() {
        Double configured = squeezeThreshold == null || squeezeThreshold.modelSqueeze() == null
                ? null : squeezeThreshold.modelSqueeze().threshold();
        return configured == null ? 0.85 : configured;
    }

    /** Policy shared by model summarization and local pruning. */
    public record ProgressiveSqueezePolicy(ModelSqueeze modelSqueeze) {
    }

    public record ModelSqueeze(Double threshold) {
        public ModelSqueeze defaultPolicy() {
            return new ModelSqueeze(0.85);
        }
    }

    /** Published by the properties owner without introducing an upward module dependency. */
    public record CompactionTuning(Integer maxSummaryAttempts) {
    }

    /**
     * Keep headroom after trimming so adding one image rarely rewrites the cached prefix again.
     *
     * @param maxImages        how many images the context may hold before a trim runs
     * @param retainImages     how many of the newest images survive a trim
     * @param roundInjectLimit how many images one tool round may deliver; independent of the two
     *                         above, because keeping fewer images in context is a cost decision while
     *                         injecting fewer is a different question about the round
     */
    public record ImageWindow(Integer maxImages, Integer retainImages, Integer roundInjectLimit) {

        /** Default of the per-round injection budget: one screenshot-heavy round rarely needs more. */
        public static final int DEFAULT_ROUND_INJECT_LIMIT = 7;

        public ImageWindow {
            maxImages = maxImages == null ? 15 : maxImages;
            retainImages = retainImages == null ? Math.max(1, maxImages / 2) : retainImages;
            roundInjectLimit = roundInjectLimit == null ? DEFAULT_ROUND_INJECT_LIMIT : roundInjectLimit;
            if (maxImages <= 0 || retainImages <= 0 || retainImages > maxImages) {
                throw new IllegalArgumentException("Image window requires 1 <= retainImages <= maxImages");
            }
            if (roundInjectLimit <= 0) {
                throw new IllegalArgumentException("Image window requires a positive roundInjectLimit");
            }
        }

        /** Keeps call sites written before the per-round budget existed on the same shape. */
        public ImageWindow(Integer maxImages, Integer retainImages) {
            this(maxImages, retainImages, null);
        }
    }

    /**
     * Budgets that stop a run which keeps calling a tool that cannot succeed.
     *
     * <p>Two bands because the way out of a failure differs: an ordinary error is fixed by changing
     * the call, while a refusal is an execution-level wall the model should stop pushing at once.</p>
     */
    public record ToolFailurePolicy(ToolFailureTuning error, ToolFailureTuning rejected) {

        public static final ToolFailurePolicy DEFAULT = new ToolFailurePolicy(null, null);

        public ToolFailurePolicy {
            error = error == null ? new ToolFailureTuning(15, 18) : error;
            rejected = rejected == null ? new ToolFailureTuning(2, 3) : rejected;
        }
    }

    /**
     * One band: tell the model at {@code warnThreshold} consecutive failures, stop the run at
     * {@code terminateThreshold}.
     *
     * <p>Both numbers are configured rather than constant, for the same reason the compaction budget
     * is: what counts as "too many retries" is a product decision, and the loop must not hard-code
     * it. Termination is strictly above the warning so the warning always has room to work.</p>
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
