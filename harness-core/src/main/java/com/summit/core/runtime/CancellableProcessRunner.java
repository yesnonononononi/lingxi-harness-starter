package com.summit.core.runtime;

import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Owns at most one running command and releases itself before publishing the result.
 *
 * <p>Use this class when the caller controls the command lifecycle: the returned
 * {@link CommandHandler} can be awaited, polled or stopped, and {@link #cancel()} stops whatever is
 * still running. Use {@link ProcessRunner} when the caller only needs the result and does not need
 * to keep a handle.</p>
 *
 * <p>The runner is stateful but reusable: a command occupies it until its completion has been
 * published, and attempts to start a second command while one is active are rejected instead of
 * silently shadowing the first one.</p>
 *
 * @see ProcessCommand
 */
public final class CancellableProcessRunner {

    private ProcessResult active;

    /**
     * Runs one command to completion and returns its result.
     *
     * @param command the process to run
     * @return the final result, never {@code null}
     * @throws IOException          when the command cannot be started, or its I/O fails
     * @throws InterruptedException when the waiting thread is interrupted; the command is stopped first
     */
    public CommandResult run(ProcessCommand command) throws IOException, InterruptedException {
        return ProcessCoordinator.waitFor(start(command));
    }

    /**
     * Starts one command without waiting for it.
     *
     * @param command the process to run
     * @return a handle whose completion releases this runner
     * @throws IOException              when the command cannot be started
     * @throws IllegalStateException    when another command is already running on this runner
     * @throws IllegalArgumentException when the command has no argv
     */
    public CommandHandler start(ProcessCommand command) throws IOException {
        Objects.requireNonNull(command, "command must not be null");
        return launch(command);
    }

    /**
     * Requests cancellation of the active command.
     *
     * <p>This only signals the process; use {@link CommandHandler#stop()} when confirmation of the
     * termination is required.</p>
     *
     * @return whether a running command was signalled
     */
    public synchronized boolean cancel() {
        return active != null && active.requestStop();
    }

    private synchronized ProcessResult launch(ProcessCommand command) throws IOException {
        if (active != null) {
            throw new IllegalStateException("A command is already running on this runner");
        }

        long started = System.nanoTime();
        ProcessBuilder builder = new ProcessBuilder(command.argv()).redirectErrorStream(true);
        if (command.workDir() != null) {
            builder.directory(Path.of(command.workDir()).toFile());
        }
        // Overrides are layered on the inherited environment: anything the command does not name keeps
        // the value this process already had.
        builder.environment().putAll(command.environment());

        ProcessResult result = new ProcessResult(builder.start());
        active = result;

        try {
            result.begin(command, started, () -> release(result));
            return result;
        } catch (RuntimeException | Error failure) {
            try {
                ProcessCoordinator.cleanup(result);
            } catch (IOException | InterruptedException cleanup) {
                failure.addSuppressed(cleanup);
            }
            release(result);
            throw failure;
        }
    }

    private synchronized void release(ProcessResult result) {
        if (active == result) {
            active = null;
        }
    }
}
