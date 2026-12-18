package com.summit.core.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The context window states itself: every component may be left unstated, and a constructed window
 * always answers with concrete values, so no consumer ever needs a null check.
 */
class ContextWindowTest {

    @Test
    void anUnstatedWindowFallsBackToTheFrameworkDefaults() {
        ContextWindow window = new ContextWindow(null, null, null);

        assertEquals(ContextWindow.DEFAULT_INPUT_TOKENS, window.inputTokens());
        assertEquals(262_144, window.inputTokens(), "the framework budget is 256K tokens");
        assertEquals(ContextWindow.DEFAULT_COMPACTION_THRESHOLD, window.compactionThreshold());
        assertEquals(0.95, window.compactionThreshold());
        assertEquals(ContextWindow.DEFAULT_SUMMARY_ATTEMPTS, window.summaryAttempts());
        assertEquals(1, window.summaryAttempts());
        assertEquals(ContextWindow.DEFAULT, window);

        assertEquals(ContextWindow.DEFAULT, ContextWindow.builder().build());
        assertEquals(ContextWindow.DEFAULT, ContextWindow.builder().inputTokens(null).build());
    }

    @Test
    void eachComponentIsNormalizedIndependently() {
        ContextWindow budgetOnly = ContextWindow.builder().inputTokens(8_000).build();
        assertEquals(8_000, budgetOnly.inputTokens());
        assertEquals(ContextWindow.DEFAULT_COMPACTION_THRESHOLD, budgetOnly.compactionThreshold());
        assertEquals(ContextWindow.DEFAULT_SUMMARY_ATTEMPTS, budgetOnly.summaryAttempts());

        ContextWindow thresholdOnly = ContextWindow.builder().compactionThreshold(0.5).build();
        assertEquals(ContextWindow.DEFAULT_INPUT_TOKENS, thresholdOnly.inputTokens());
        assertEquals(0.5, thresholdOnly.compactionThreshold());
        assertEquals(ContextWindow.DEFAULT_SUMMARY_ATTEMPTS, thresholdOnly.summaryAttempts());

        ContextWindow attemptsOnly = ContextWindow.builder().summaryAttempts(3).build();
        assertEquals(ContextWindow.DEFAULT_INPUT_TOKENS, attemptsOnly.inputTokens());
        assertEquals(ContextWindow.DEFAULT_COMPACTION_THRESHOLD, attemptsOnly.compactionThreshold());
        assertEquals(3, attemptsOnly.summaryAttempts());
    }

    @Test
    void anExplicitValueReplacesTheDefaultAndToBuilderKeepsTheRest() {
        ContextWindow stated = ContextWindow.builder()
                .inputTokens(2_000).compactionThreshold(0.8).summaryAttempts(2).build();
        assertEquals(new ContextWindow(2_000, 0.8, 2), stated);

        ContextWindow widened = stated.toBuilder().inputTokens(9_000).build();
        assertEquals(new ContextWindow(9_000, 0.8, 2), widened);
    }

    @Test
    void theThresholdExtremesAreAccepted() {
        assertEquals(0.01, ContextWindow.builder().compactionThreshold(0.01).build().compactionThreshold());
        assertEquals(0.99, ContextWindow.builder().compactionThreshold(0.99).build().compactionThreshold());
        assertEquals(1, ContextWindow.builder().inputTokens(1).build().inputTokens());
    }

    @Test
    void aNonPositiveBudgetIsRejectedAtConstruction() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> ContextWindow.builder().inputTokens(0).build());
        assertTrue(zero.getMessage().contains("inputTokens"), zero.getMessage());

        IllegalArgumentException negative = assertThrows(IllegalArgumentException.class,
                () -> new ContextWindow(-1, null, null));
        assertTrue(negative.getMessage().contains("-1"), negative.getMessage());
    }

    @Test
    void aThresholdOutsideTheOpenUnitRangeIsRejectedIncludingNaNAndInfinities() {
        for (double rejected : new double[]{0.0, 1.0, -0.1, 1.5, Double.NaN,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> ContextWindow.builder().compactionThreshold(rejected).build(),
                    "threshold " + rejected + " must not be accepted");
            assertTrue(error.getMessage().contains("compactionThreshold"), error.getMessage());
        }
    }

    @Test
    void aNonPositiveSummaryAttemptBudgetIsRejectedAtConstruction() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> ContextWindow.builder().summaryAttempts(0).build());
        assertTrue(zero.getMessage().contains("summaryAttempts"), zero.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new ContextWindow(null, null, -3));
    }
}
