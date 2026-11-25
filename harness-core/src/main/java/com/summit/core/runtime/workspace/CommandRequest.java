package com.summit.core.runtime.workspace;

import com.summit.core.runtime.ProcessCommand;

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
 * @param command        raw command text, without a framework-added shell wrapper
 * @param shell          interpreter to use, or {@code null} for the workspace default
 * @param workDir        working directory for the process, or {@code null} for the workspace root
 * @param charset        charset used to decode the combined stdout/stderr stream
 * @param timeout        execution deadline, or {@code null} when the command may run until it exits
 * @param maxOutputChars characters retained from the output, {@link Long#MAX_VALUE} for all of them
 * @see WorkspaceCommands
 */
public record CommandRequest(String command, ShellType shell, String workDir, Charset charset,
                             Duration timeout, long maxOutputChars) {

    /** Validates the request so that a constructed request can always be executed. */
    public CommandRequest {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command must not be blank");
        }
        Objects.requireNonNull(charset, "charset must not be null");
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
            throw new IllegalArgumentException("Timeout must be positive; use null for no deadline");
        }
        if (maxOutputChars < 0) {
            throw new IllegalArgumentException("Output limit must not be negative");
        }
    }

    /**
     * Starts building a request for {@code command}.
     *
     * @param command raw command text, already in the syntax of the selected shell
     * @return a builder whose defaults are the workspace shell, the workspace root as working
     *         directory, UTF-8 output decoding, no deadline and unlimited retained output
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
        return new CommandRequest(command, shell, workDir, charset, timeout, maxOutputChars);
    }

    /**
     * Returns a copy of this request with another output budget.
     *
     * @param maxOutputChars characters to retain, {@link Long#MAX_VALUE} for all of them
     * @return the copy, with every other option preserved
     */
    public CommandRequest withMaxOutputChars(long maxOutputChars) {
        return new CommandRequest(command, shell, workDir, charset, timeout, maxOutputChars);
    }

    /**
     * Converts this request into a process command for the argv a shell built from it.
     *
     * <p>All execution policy (working directory, charset, deadline, output budget) is transferred
     * here, in one place, so no implementation can quietly apply a different default.</p>
     *
     * @param argv executable and arguments built from {@link #command()} by the selected shell
     * @return the process command carrying this request's policy
     */
    public ProcessCommand toProcessCommand(List<String> argv) {
        return ProcessCommand.builder(argv)
                .workDir(workDir)
                .charset(charset)
                .timeout(timeout)
                .maxOutputChars(maxOutputChars)
                .build();
    }

    /** Mutable builder for {@link CommandRequest}; not thread-safe and not reusable. */
    public static final class Builder {

        private final String command;
        private ShellType shell;
        private String workDir;
        private Charset charset = StandardCharsets.UTF_8;
        private Duration timeout;
        private long maxOutputChars = Long.MAX_VALUE;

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
            this.maxOutputChars = maxOutputChars;
            return this;
        }

        /** @return the immutable, validated request */
        public CommandRequest build() {
            return new CommandRequest(command, shell, workDir, charset, timeout, maxOutputChars);
        }
    }
}
