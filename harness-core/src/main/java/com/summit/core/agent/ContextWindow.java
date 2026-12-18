package com.summit.core.agent;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Input window of one execution's context: how many tokens a single model request may carry, the
 * occupancy ratio that starts compaction, and how many summarize attempts one trigger window may
 * spend.
 *
 * <p>The request states the window; the framework holds no application-level setting for it. Every
 * component may be left unstated and the compact constructor fills the framework defaults, so a
 * constructed instance always answers with concrete values and never needs a null check.</p>
 *
 * <p>Out-of-range values are rejected in the compact constructor, i.e. when the request is built or
 * decoded — a window that cannot work never reaches the loop, and no consumer has to decide what a
 * negative budget or a ratio above one would mean.</p>
 *
 * @param inputTokens         input token budget of one model request, defaults to
 *                            {@value #DEFAULT_INPUT_TOKENS}
 * @param compactionThreshold occupancy ratio in (0,1) that opens the compaction band, defaults to
 *                            {@value #DEFAULT_COMPACTION_THRESHOLD}
 * @param summaryAttempts     summarize attempts allowed in one trigger window, defaults to
 *                            {@value #DEFAULT_SUMMARY_ATTEMPTS}
 */
@Builder(toBuilder = true)
@Jacksonized
public record ContextWindow(Integer inputTokens, Double compactionThreshold, Integer summaryAttempts) {

    /** The framework default input budget: 256K tokens. */
    public static final int DEFAULT_INPUT_TOKENS = 256 * 1024;

    /** The framework default compaction trigger, stated as an occupancy ratio. */
    public static final double DEFAULT_COMPACTION_THRESHOLD = 0.95;

    /** The framework default summarize budget of one trigger window. */
    public static final int DEFAULT_SUMMARY_ATTEMPTS = 1;

    /** The framework default window: 256K input budget, 0.95 trigger, one summarize attempt. */
    public static final ContextWindow DEFAULT = new ContextWindow(null, null, null);

    public ContextWindow {
        inputTokens = budget(inputTokens);
        compactionThreshold = threshold(compactionThreshold);
        summaryAttempts = attempts(summaryAttempts);
    }

    /**
     * Fills the framework default budget and rejects a non-positive one.
     *
     * <p>Each component is normalized by a private helper instead of inline: the compact
     * constructor is the record's canonical constructor, which mutation testing treats as
     * compiler-generated code and never mutates. The invariants live here so the mutation gate
     * still reaches them.</p>
     */
    private static int budget(Integer stated) {
        int tokens = stated == null ? DEFAULT_INPUT_TOKENS : stated;
        if (tokens <= 0) {
            throw new IllegalArgumentException("Context window inputTokens must be positive but was " + tokens);
        }
        return tokens;
    }

    /** Fills the framework default trigger and rejects a ratio outside (0,1), NaN and infinities. */
    private static double threshold(Double stated) {
        double value = stated == null ? DEFAULT_COMPACTION_THRESHOLD : stated;
        // Written as a negated range test on purpose: it also rejects NaN and both infinities.
        if (!(value > 0 && value < 1)) {
            throw new IllegalArgumentException(
                    "Context window compactionThreshold must be in (0,1) but was " + value);
        }
        return value;
    }

    /** Fills the framework default attempt budget and rejects a non-positive one. */
    private static int attempts(Integer stated) {
        int value = stated == null ? DEFAULT_SUMMARY_ATTEMPTS : stated;
        if (value <= 0) {
            throw new IllegalArgumentException(
                    "Context window summaryAttempts must be positive but was " + value);
        }
        return value;
    }
}
