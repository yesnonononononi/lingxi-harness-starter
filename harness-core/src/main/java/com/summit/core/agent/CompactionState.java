package com.summit.core.agent;

/**
 * Immutable snapshot of how far the context compaction of one execution has progressed.
 *
 * <p>Two lifecycles live side by side and must not be conflated, which is exactly why they travel
 * as one value object instead of scattered fields:</p>
 *
 * <ul>
 *   <li>{@link #summaryAttempts()} counts the summarize attempts of the <b>current trigger
 *       window</b> (a long task may summarize many times, so it is not an execution-lifetime
 *       counter); it is only ever incremented <em>before</em> the summarize model is called, and
 *       reset to zero when the context is observed back in the safe zone;</li>
 *   <li>{@link #summaryUnavailable()} is an <b>execution-level</b> latch: once a summarize failed
 *       (exception, unusable output, no compact model configured, attempt budget spent while still
 *       over the threshold) the execution never summarizes again.</li>
 * </ul>
 *
 * <p><b>One writer per field</b> (design §3.3.4): the runtime boundary checker owns
 * {@code summaryAttempts}, {@code summaryUnavailable} and {@code latchedWindow}; the conversation
 * manager advances {@code summaryGeneration} and resets {@code pruneGeneration}, while the pruner
 * advances that fallback stage. A rebuild must never reset the attempt counter or clear the
 * unavailable latch — doing so silently lifts the attempt ceiling of every execution.</p>
 *
 * <p><b>Why the latch remembers its window.</b> The request states the context window and an
 * application may revise it mid-run, so a verdict reached under one window (attempts spent, or a
 * summary that could not shrink the context) says nothing about another one. {@link #latchedWindow}
 * records the window the verdict was reached under, which lets {@link #reconcile} open a fresh
 * trigger window when the business side changes it — without that, actively tightening the budget
 * would leave pruning as the only band and end in a hard budget failure.</p>
 *
 * @param summaryGeneration  number of successful summary generations; {@code 0} = original history,
 *                           {@code N} = the context was rebuilt from the N-th summary
 * @param summaryAttempts    summarize attempts spent in the current trigger window
 * @param summaryUnavailable whether summarization is closed for this execution
 * @param pruneGeneration    highest fallback stage reached in this summary generation: 0 = untouched,
 *                           1 = historical assistant text with the latest user turn intact,
 *                           2 = the latest user turn also reduced to text and its last tool group
 * @param latchedWindow      the window under which the current verdict was reached, or {@code null}
 *                           when nothing was latched yet (including snapshots written before the
 *                           window moved onto the request)
 */
public record CompactionState(
        int summaryGeneration,
        int summaryAttempts,
        boolean summaryUnavailable,
        int pruneGeneration,
        ContextWindow latchedWindow
) {

    /** The state of a context that was never compacted. */
    private static final CompactionState NONE = new CompactionState(0, 0, false, 0, null);

    public CompactionState {
        if (summaryGeneration < 0) {
            throw new IllegalArgumentException("summaryGeneration must not be negative: " + summaryGeneration);
        }
        if (summaryAttempts < 0) {
            throw new IllegalArgumentException("summaryAttempts must not be negative: " + summaryAttempts);
        }
        if (pruneGeneration < 0 || pruneGeneration > 2) {
            throw new IllegalArgumentException("pruneGeneration must be a stage in [0, 2]: " + pruneGeneration);
        }
    }

    /**
     * The state of a context that was never compacted.
     *
     * @return the initial state, safe to share because this type is immutable
     */
    public static CompactionState none() {
        return NONE;
    }

    // --- immutable per-field updates ---------------------------------------------------

    /**
     * Replaces the summary generation.
     *
     * @param value the new generation, zero or positive
     * @return a new state carrying that generation
     */
    public CompactionState withSummaryGeneration(int value) {
        return new CompactionState(value, summaryAttempts, summaryUnavailable, pruneGeneration, latchedWindow);
    }

    /**
     * Replaces the attempt counter of the current trigger window.
     *
     * @param value the new attempt count, zero or positive
     * @return a new state carrying that count
     */
    public CompactionState withSummaryAttempts(int value) {
        return new CompactionState(summaryGeneration, value, summaryUnavailable, pruneGeneration, latchedWindow);
    }

    /**
     * Replaces the execution-level "summarization is closed" latch.
     *
     * @param value the new latch value
     * @return a new state carrying that latch
     */
    public CompactionState withSummaryUnavailable(boolean value) {
        return new CompactionState(summaryGeneration, summaryAttempts, value, pruneGeneration, latchedWindow);
    }

    /**
     * Replaces the fallback stage inside the current summary generation.
     *
     * @param value 0 for untouched, 1 for historical text, or 2 for a reduced latest user turn
     * @return a new state carrying that stage
     */
    public CompactionState withPruneGeneration(int value) {
        return new CompactionState(summaryGeneration, summaryAttempts, summaryUnavailable, value, latchedWindow);
    }

    // --- semantic transitions (one caller each) ----------------------------------------

    /**
     * Counts one summarize attempt and remembers the window it was spent under. Written by the
     * boundary checker <b>before</b> the summarize model is invoked, so a throwing call is still
     * counted.
     *
     * @param window the context window the attempt is judged by
     * @return a new state with the attempt counter incremented by one
     */
    public CompactionState beforeSummaryAttempt(ContextWindow window) {
        return new CompactionState(summaryGeneration, summaryAttempts + 1, summaryUnavailable, pruneGeneration,
                window);
    }

    /**
     * Opens a new trigger window: the context observed after a successful summary is back below
     * the model threshold, so the attempt budget is available again.
     *
     * @return a new state with the attempt counter reset to zero and no latched window
     */
    public CompactionState summaryWindowReset() {
        return new CompactionState(summaryGeneration, 0, summaryUnavailable, pruneGeneration, null);
    }

    /**
     * Closes summarization for the rest of this execution, remembering the window the verdict was
     * reached under. Idempotent, and never reverted by the compaction itself.
     *
     * @param window the context window the verdict was reached under
     * @return a new state with the unavailable latch set
     */
    public CompactionState summarizationUnavailable(ContextWindow window) {
        return new CompactionState(summaryGeneration, summaryAttempts, true, pruneGeneration, window);
    }

    /**
     * Records a successful context rebuild from a summary. Written by the conversation manager after
     * {@code rebuildContext} replaced the session messages.
     *
     * <p>The attempt counter, the unavailable latch and the latched window are carried over
     * untouched: a rebuild proves nothing about the attempt budget, and resetting them here is the
     * regression that lets an execution summarize forever.</p>
     *
     * @return a new state with the summary generation advanced and the prune generation reset
     */
    public CompactionState afterSummaryRebuild() {
        return new CompactionState(summaryGeneration + 1, summaryAttempts, summaryUnavailable, 0, latchedWindow);
    }

    /**
     * Advances the fallback stage inside the current context generation.
     *
     * @return a new state at the next stage, capped at a reduced latest user turn
     */
    public CompactionState afterPrune() {
        return withPruneGeneration(Math.min(2, pruneGeneration + 1));
    }

    /**
     * Opens a new trigger window when the execution's window changed since the verdict was reached.
     *
     * <p>Only a window that was actually latched can be revised: a state written before the window
     * moved onto the request carries none, and its execution-level latch stays exactly as stored.
     * The generation counters and the prune stage are untouched — a rebuild did happen and that fact
     * does not change with the window.</p>
     *
     * @param current the window in force now
     * @return a state with the summarize budget reopened, or this state when nothing changed
     */
    public CompactionState reconcile(ContextWindow current) {
        if (latchedWindow == null || latchedWindow.equals(current)) {
            return this;
        }
        return new CompactionState(summaryGeneration, 0, false, pruneGeneration, null);
    }
}
