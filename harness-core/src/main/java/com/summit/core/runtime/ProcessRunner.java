package com.summit.core.runtime;

import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;

import java.io.IOException;

/**
 * Stateless convenience calls for commands nobody needs a handle to.
 *
 * <p>Every call creates an independent {@link CancellableProcessRunner}, so the command cannot be
 * cancelled from outside and is never shared with another caller. Callers that need cancellation,
 * output snapshots or an explicit stop keep their own {@link CancellableProcessRunner} instead.</p>
 *
 * @see ProcessCommand
 */
public final class ProcessRunner {

    private ProcessRunner() {
    }

    /**
     * Runs one command to completion on a dedicated runner.
     *
     * @param command the process to run
     * @return the final result, never {@code null}
     * @throws IOException          when the command cannot be started, or its I/O fails
     * @throws InterruptedException when the waiting thread is interrupted; the command is stopped first
     */
    public static CommandResult run(ProcessCommand command) throws IOException, InterruptedException {
        return new CancellableProcessRunner().run(command);
    }

    /**
     * Starts one command on a dedicated runner that nobody can reach any more.
     *
     * @param command the process to run
     * @return a handle that completes on its own, including its own timeout and cleanup
     * @throws IOException when the command cannot be started
     */
    public static CommandHandler start(ProcessCommand command) throws IOException {
        return new CancellableProcessRunner().start(command);
    }
}
