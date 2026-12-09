package com.summit.core.runtime;

import java.io.IOException;

/**
 * Receives decoded output chunks of one command while it runs.
 *
 * <p>This is the streaming half of the command contract: a listener sees the text as it arrives,
 * including the output that {@link ProcessCommand#maxOutputChars()} discards from the retained
 * snapshot. It is what a user interface renders from; the retained output returned by the run is
 * what a tool reports.</p>
 *
 * <h2>Threading and ordering</h2>
 * <p>Every call happens on the thread that drains the child's combined stdout/stderr, one call per
 * decoded chunk, in output order, and never after the command's result has been published. The chunk
 * boundaries are arbitrary: a caller must treat them as a stream and never as complete lines.</p>
 *
 * <h2>What a listener must not do</h2>
 * <ul>
 *   <li><b>Do not block.</b> A slow listener stops the drain thread, the child's pipe fills up and the
 *       command stalls. Queue or coalesce the chunk and return; publish it from another thread.</li>
 *   <li><b>Do not throw.</b> An {@link IOException} means "output could not be consumed", so the
 *       command is terminated and the failure is reported as the command's failure. Dropping a UI
 *       frame is never a reason to kill a running command.</li>
 * </ul>
 *
 * @see ProcessCommand#outputListener()
 */
@FunctionalInterface
public interface ProcessOutputListener {
    /**
     * Receives one decoded chunk of the command's combined stdout/stderr.
     *
     * @param text decoded characters, never empty for a delivered chunk
     * @throws IOException when the output cannot be consumed; the command is then terminated
     */
    void onOutput(String text) throws IOException;
}
