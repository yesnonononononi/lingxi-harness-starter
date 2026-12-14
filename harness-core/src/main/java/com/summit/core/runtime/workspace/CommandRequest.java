package com.summit.core.runtime.workspace;

import com.summit.core.runtime.OutputBudget;
import com.summit.core.runtime.OutputRetention;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.ProcessOutputListener;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * One command a caller asks a workspace to run, expressed as shell text plus execution policy.
 *
 * <p>{@link WorkspaceCommands} takes this instead of seven positional arguments, so a call site says
 * what each value is and the same request can be logged, retried or replayed as a value.</p>
 *
 * <p>The request carries <em>no</em> shell wrapper: {@link #command()} is the raw script the caller
 * wrote, and {@link #shell()} selects the interpreter that runs it. A {@code null} shell means "the
 * workspace default"; a shell that the platform cannot run must fail instead of falling back to
 * another interpreter.</p>
 *
 * <p>Limits have the same meaning as in {@link ProcessCommand}: a {@code null}
 * {@link #timeout()} means no deadline, and {@link #maxOutputChars()} counts retained characters
 * with {@link Long#MAX_VALUE} meaning unlimited.</p>
 *
 * <p>{@link #outputListener()} is how a caller watches the command <em>while</em> it runs, which is
 * what a user interface needs; the returned {@code CommandResult} and
 * {@code CommandHandler#outputSnapshot()} stay the settled view for callers that only report the
 * outcome. Both are fed from the same pipe, so a listener never changes what the snapshot contains —
 * it only sees the chunks earlier, and also sees the chunks the budget has already discarded.</p>
 *
 * @param command        raw command text, without a framework-added shell wrapper
 * @param shell          interpreter to use, or {@code null} for the workspace default
 * @param workDir        working directory for the process, or {@code null} for the workspace root
 * @param charset        charset used to decode the combined stdout/stderr stream
 * @param timeout        execution deadline, or {@code null} when the command may run until it exits
 * @param outputBudget   retention budget for captured output (character or token based)
 * @param outputRetention which slice of an oversized output is retained
 * @param outputListener observer called with decoded chunks while the command runs, or {@code null}
 * @see WorkspaceCommands
 * @see ProcessOutputListener
 */
public record CommandRequest(String command, ShellType shell, String workDir, Charset charset,
                             Duration timeout, OutputBudget outputBudget, OutputRetention outputRetention,
                             ProcessOutputListener outputListener) {

    /** Validates the request so that a constructed request can always be executed. */
    public CommandRequest {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command must not be blank");
        }
        Objects.requireNonNull(charset, "charset must not be null");
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
            throw new IllegalArgumentException("Timeout must be positive; use null for no deadline");
        }
        outputBudget = outputBudget == null ? OutputBudget.UNLIMITED : outputBudget;
        outputRetention = outputRetention == null ? OutputRetention.HEAD : outputRetention;
    }

    /** Preserves the 7-argument character-budget constructor with default head-only retention. */
    public CommandRequest(String command, ShellType shell, String workDir, Charset charset,
                          Duration timeout, long maxOutputChars, ProcessOutputListener outputListener) {
        this(command, shell, workDir, charset, timeout, OutputBudget.chars(maxOutputChars),
                OutputRetention.HEAD, outputListener);
    }

    /** @return retained character limit, or {@link Long#MAX_VALUE} when token-bounded or unlimited */
    public long maxOutputChars() {
        return outputBudget instanceof OutputBudget.Chars chars ? chars.maxChars() : Long.MAX_VALUE;
    }

    /**
     * Starts building a request for {@code command}.
     *
     * @param command raw command text, already in the syntax of the selected shell
     * @return a builder whose defaults are the workspace shell, the workspace root as working
     *         directory, UTF-8 output decoding, no deadline, unlimited retained output and no
     *         output listener
     */
    public static Builder builder(String command) {
        return new Builder(command);
    }

    /**
     * Returns a copy of this request with another working directory.
     *
     * @param workDir working directory the caller resolved for this invocation
     * @return the copy, with every other option preserved
     */
    public CommandRequest withWorkDir(String workDir) {
        return new CommandRequest(command, shell, workDir, charset, timeout, outputBudget, outputRetention, outputListener);
    }

    /**
     * Returns a copy of this request with another output budget.
     *
     * @param maxOutputChars characters to retain, {@link Long#MAX_VALUE} for all of them
     * @return the copy, with every other option preserved
     */
    public CommandRequest withMaxOutputChars(long maxOutputChars) {
        return withOutputBudget(OutputBudget.chars(maxOutputChars));
    }

    /**
     * Returns a copy of this request with another output budget.
     *
     * @param outputBudget retention budget (character or token based), or {@code null} for unlimited
     * @return the copy, with every other option preserved
     */
    public CommandRequest withOutputBudget(OutputBudget outputBudget) {
        return new CommandRequest(command, shell, workDir, charset, timeout, outputBudget, outputRetention, outputListener);
    }

    /**
     * Returns a copy of this request with another output retention policy.
     *
     * @param outputRetention retention policy, or {@code null} for head-only
     * @return the copy, with every other option preserved
     */
    public CommandRequest withOutputRetention(OutputRetention outputRetention) {
        return new CommandRequest(command, shell, workDir, charset, timeout, outputBudget, outputRetention, outputListener);
    }

    /**
     * Returns a copy of this request that streams its output to {@code outputListener}.
     *
     * <p>Used by callers that own the consumer of the output - a background task rendering into a
     * user interface, for example - instead of the tool call that simply reports the result.</p>
     *
     * @param outputListener observer of decoded chunks while the command runs, or {@code null} to stop
     *                       streaming
     * @return the copy, with every other option preserved
     */
    public CommandRequest withOutputListener(ProcessOutputListener outputListener) {
        return new CommandRequest(command, shell, workDir, charset, timeout, outputBudget, outputRetention, outputListener);
    }

    /**
     * Converts this request into a process command for the argv a shell built from it.
     *
     * <p>All execution policy (working directory, charset, deadline, output budget, output listener)
     * is transferred here, in one place, so no implementation can quietly drop an option or apply a
     * different default.</p>
     *
     * @param argv executable and arguments built from {@link #command()} by the selected shell
     * @return the process command carrying this request's policy
     */
    public ProcessCommand toProcessCommand(List<String> argv) {
        return ProcessCommand.builder(argv)
                .workDir(workDir)
                .charset(charset)
                .timeout(timeout)
                .outputBudget(outputBudget)
                .outputRetention(outputRetention)
                .outputListener(outputListener)
                .build();
    }

    /** Mutable builder for {@link CommandRequest}; not thread-safe and not reusable. */
    public static final class Builder {

        private final String command;
        private ShellType shell;
        private String workDir;
        private Charset charset = StandardCharsets.UTF_8;
        private Duration timeout;
        private OutputBudget outputBudget = OutputBudget.UNLIMITED;
        private OutputRetention outputRetention = OutputRetention.HEAD;
        private ProcessOutputListener outputListener;

        private Builder(String command) {
            this.command = command;
        }

        /**
         * @param shell interpreter for this invocation, or {@code null} for the workspace default
         * @return this builder
         */
        public Builder shell(ShellType shell) {
            this.shell = shell;
            return this;
        }

        /**
         * @param workDir working directory for this invocation, or {@code null} for the workspace root
         * @return this builder
         */
        public Builder workDir(String workDir) {
            this.workDir = workDir;
            return this;
        }

        /**
         * @param charset charset used to decode the combined stdout/stderr stream
         * @return this builder
         */
        public Builder charset(Charset charset) {
            this.charset = charset;
            return this;
        }

        /**
         * @param timeout positive deadline, or {@code null} when the command has none
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /**
         * @param maxOutputChars characters to retain, {@link Long#MAX_VALUE} for all of them
         * @return this builder
         */
        public Builder maxOutputChars(long maxOutputChars) {
            this.outputBudget = OutputBudget.chars(maxOutputChars);
            return this;
        }

        /**
         * @param outputBudget retention budget (character or token based), or {@code null} for unlimited
         * @return this builder
         */
        public Builder outputBudget(OutputBudget outputBudget) {
            this.outputBudget = outputBudget == null ? OutputBudget.UNLIMITED : outputBudget;
            return this;
        }

        /**
         * @param outputRetention which section of an oversized output is retained, or {@code null} for head-only
         * @return this builder
         */
        public Builder outputRetention(OutputRetention outputRetention) {
            this.outputRetention = outputRetention == null ? OutputRetention.HEAD : outputRetention;
            return this;
        }

        /**
         * @param outputListener observer of decoded chunks while the command runs, or {@code null}
         *                       to only report the settled result
         * @return this builder
         */
        public Builder outputListener(ProcessOutputListener outputListener) {
            this.outputListener = outputListener;
            return this;
        }

        /** @return the immutable, validated request */
        public CommandRequest build() {
            return new CommandRequest(command, shell, workDir, charset, timeout, outputBudget, outputRetention, outputListener);
        }
    }
}
