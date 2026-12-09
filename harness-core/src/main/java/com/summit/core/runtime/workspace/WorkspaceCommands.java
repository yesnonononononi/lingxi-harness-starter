package com.summit.core.runtime.workspace;

import com.summit.core.runtime.CommandHandler;

import java.io.IOException;

/**
 * Command execution capability of one workspace.
 *
 * <p>An implementation is the only place that knows how its workspace runs commands: it chooses the
 * shell, wraps the script, and hands the process to its sandbox. Callers pass raw command text in a
 * {@link CommandRequest} and never add {@code cmd /c}, {@code powershell -Command} or {@code sh -c}
 * themselves; they also never assemble process argv or probe for interpreters.</p>
 *
 * <p>Shell selection and wrapping are separate from authorization: selecting a shell must not weaken
 * the isolation policy the workspace enforces.</p>
 *
 * <p>Output reaches the caller on two channels and every implementation must serve both: the settled
 * result ({@code CommandResult}, {@code CommandHandler#outputSnapshot()}) is what a tool reports, and
 * {@link CommandRequest#outputListener()} is the live stream a user interface renders from. Skipping
 * the listener because a sandboxed pipe is drained natively is a defect, not an optimisation.</p>
 *
 * @see CommandRequest
 */
public interface WorkspaceCommands {

    /**
     * Executes one command and waits for it to finish.
     *
     * <p>The request's output listener, when present, is called while the command runs; the returned
     * result is the settled view published afterwards.</p>
     *
     * @param request command text plus the policy to execute it with
     * @return the final result, never {@code null}
     * @throws IOException          when the command cannot be started, or its I/O fails
     * @throws InterruptedException when the waiting thread is interrupted; the implementation stops
     *                              the command before propagating
     */
    CommandResult execute(CommandRequest request) throws IOException, InterruptedException;

    /**
     * Starts one command without waiting for it.
     *
     * <p>The returned handle owns the process: callers decide whether to wait with
     * {@link CommandHandler#await()} or to stop it with {@link CommandHandler#stop()}. Output is
     * streamed to {@link CommandRequest#outputListener()} from the moment the command starts, so a
     * caller that never waits still sees the output as it arrives.</p>
     *
     * @param request command text plus the policy to execute it with
     * @return a handle for the running command
     * @throws IOException          when the command cannot be started
     * @throws InterruptedException when preparing the command is interrupted; the implementation
     *                              stops whatever it already started before propagating
     */
    default CommandHandler startCommand(CommandRequest request) throws IOException, InterruptedException {
        throw new UnsupportedOperationException("Background command execution is not supported by this runtime");
    }

    /**
     * Result of a command executed through a workspace.
     *
     * @param exitCode  process exit code; meaningless when {@code timedOut}
     * @param output    combined stdout/stderr, possibly truncated to the requested budget
     * @param truncated whether the output exceeded the character budget
     * @param timedOut  whether the process was killed because its deadline passed
     */
    record CommandResult(int exitCode, String output, boolean truncated, boolean timedOut) {

        /** @return whether the command exited with code {@code 0} */
        public boolean isSuccess() {
            return exitCode == 0;
        }
    }
}
