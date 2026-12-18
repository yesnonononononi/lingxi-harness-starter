package com.summit.core.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compaction state carries two lifecycles side by side — the attempt counter of the current
 * trigger window and the execution-level "summarization is closed" latch — and remembers the window
 * both verdicts were reached under.
 */
class CompactionStateTest {

    private static final ContextWindow WINDOW = ContextWindow.builder().inputTokens(1_000).build();
    private static final ContextWindow WIDER = ContextWindow.builder().inputTokens(2_000).build();

    @Test
    void aContextThatWasNeverCompactedStartsUntouched() {
        CompactionState none = CompactionState.none();

        assertEquals(0, none.summaryGeneration());
        assertEquals(0, none.summaryAttempts());
        assertFalse(none.summaryUnavailable());
        assertEquals(0, none.pruneGeneration());
        assertNull(none.latchedWindow());
        assertEquals(new CompactionState(0, 0, false, 0, null), none);
    }

    @Test
    void eachUpdateReplacesOneComponentAndKeepsTheRest() {
        CompactionState state = CompactionState.none()
                .withSummaryGeneration(2).withSummaryAttempts(1)
                .withSummaryUnavailable(true).withPruneGeneration(1);

        assertEquals(new CompactionState(2, 1, true, 1, null), state);
        assertEquals(2, state.withSummaryAttempts(0).summaryGeneration());
        assertEquals(1, state.withSummaryGeneration(3).summaryAttempts());
        assertEquals(2, state.withSummaryUnavailable(false).summaryGeneration());
        assertEquals(2, state.withPruneGeneration(2).pruneGeneration());
        assertEquals(1, state.withPruneGeneration(2).summaryAttempts(), "an update carries the other components over");
    }

    @Test
    void aSummarizeAttemptIsCountedAndLatchedUnderTheWindowItWasJudgedBy() {
        CompactionState state = CompactionState.none().withSummaryGeneration(1).beforeSummaryAttempt(WINDOW);

        assertEquals(1, state.summaryGeneration());
        assertEquals(1, state.summaryAttempts());
        assertFalse(state.summaryUnavailable());
        assertEquals(WINDOW, state.latchedWindow());

        assertEquals(2, state.beforeSummaryAttempt(WIDER).summaryAttempts(),
                "the counter keeps counting within the same trigger window");
    }

    @Test
    void closingSummarizationRemembersTheWindowOfTheVerdict() {
        CompactionState state = CompactionState.none().withSummaryAttempts(1).summarizationUnavailable(WINDOW);

        assertTrue(state.summaryUnavailable());
        assertEquals(1, state.summaryAttempts());
        assertEquals(WINDOW, state.latchedWindow());
        assertTrue(state.summarizationUnavailable(WIDER).summaryUnavailable(), "the latch is idempotent");
    }

    @Test
    void observingTheSafeZoneResetsTheAttemptsAndForgetsTheWindow() {
        CompactionState closed = CompactionState.none().summarizationUnavailable(WINDOW).summaryWindowReset();

        assertEquals(0, closed.summaryAttempts());
        assertNull(closed.latchedWindow(), "a fresh trigger window is judged by its own window");
        assertTrue(closed.summaryUnavailable(), "the execution-level latch is not cleared by a new window");
    }

    @Test
    void aSummaryRebuildAdvancesTheGenerationAndCarriesTheVerdictOver() {
        CompactionState state = new CompactionState(1, 1, true, 2, WINDOW).afterSummaryRebuild();

        assertEquals(2, state.summaryGeneration());
        assertEquals(0, state.pruneGeneration());
        assertEquals(1, state.summaryAttempts(), "a rebuild must never reset the attempt counter");
        assertTrue(state.summaryUnavailable(), "a rebuild must never clear the unavailable latch");
        assertEquals(WINDOW, state.latchedWindow());
    }

    @Test
    void pruningAdvancesTheStageAndCapsAtAReducedLatestTurn() {
        CompactionState first = CompactionState.none().afterPrune();
        assertEquals(1, first.pruneGeneration());

        CompactionState second = first.afterPrune();
        assertEquals(2, second.pruneGeneration());

        assertEquals(2, second.afterPrune().pruneGeneration(), "the fallback stage is capped at two");
        assertEquals(1, second.withPruneGeneration(0).afterPrune().pruneGeneration(),
                "the stage advances from whatever generation is stated");
    }

    @Test
    void reconcilingUnderTheSameWindowKeepsTheStateAsIs() {
        CompactionState state = new CompactionState(2, 1, true, 1, WINDOW);

        assertSame(state, state.reconcile(WINDOW));
        assertSame(state, state.reconcile(ContextWindow.builder().inputTokens(1_000).build()),
                "an equal window is the same window");
    }

    @Test
    void reconcilingUnderARevisedWindowOpensAFreshTriggerWindow() {
        CompactionState state = new CompactionState(2, 1, true, 1, WINDOW);

        CompactionState reconciled = state.reconcile(WIDER);

        assertEquals(0, reconciled.summaryAttempts(), "a new window gets its own attempt budget");
        assertFalse(reconciled.summaryUnavailable(), "a verdict of another window does not bind this one");
        assertNull(reconciled.latchedWindow());
        assertEquals(2, reconciled.summaryGeneration(), "the rebuilds that happened did happen");
        assertEquals(1, reconciled.pruneGeneration(), "the fallback stage is independent of the window");
    }

    @Test
    void reconcilingALegacySnapshotWithoutALatchedWindowLeavesTheLatchUntouched() {
        CompactionState legacy = new CompactionState(1, 1, true, 2, null);

        assertSame(legacy, legacy.reconcile(WIDER),
                "a state written before the window moved onto the request carries no verdict window to revise");
        assertSame(legacy, legacy.reconcile(WINDOW));
    }

    @Test
    void aNegativeCounterOrAnOutOfRangeStageIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new CompactionState(-1, 0, false, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new CompactionState(0, -1, false, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new CompactionState(0, 0, false, -1, null));
        assertThrows(IllegalArgumentException.class, () -> new CompactionState(0, 0, false, 3, null));
    }
}
