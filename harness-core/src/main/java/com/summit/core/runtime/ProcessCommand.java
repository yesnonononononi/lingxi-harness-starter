package com.summit.core.runtime;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The complete description of one process run: the argv to launch plus the policy that governs it.
 *
 * <p>This is the process layer's single command description. Runners take it instead of a long
 * positional parameter list, so every call site names what it passes and one new option never has
 * to be threaded through a family of overloads.</p>
 *
 * <p>Every option has exactly one meaning in every implementation, on every platform:</p>
 * <ul>
 *   <li>{@link #timeout()} is {@code null} when the command has no deadline, and a positive
 *       duration otherwise; a non-positive duration is rejected instead of being guessed at;</li>
 *   <li>{@link #maxOutputChars()} is a count of <em>retained</em> characters:
 *       {@link Long#MAX_VALUE} keeps everything, {@code 0} keeps nothing and reports truncation,
 *       negatives are rejected;</li>
 *   <li>{@link #workDir()} is {@code null} when the child inherits the caller's working directory;</li>
 *   <li>{@link #stdin()} is written in full and then closed, so an empty array still delivers EOF;</li>
 *   <li>{@link #environment()} is layered over the environment the child would inherit: a key it names
 *       replaces the inherited value of that name, and every other variable is left untouched.</li>
 * </ul>
 *
 * <p>Instances are immutable and validated on construction: a {@code ProcessCommand} that exists can
 * be launched, so option errors surface at the call site rather than after a process has started.</p>
 *
 * @see CancellableProcessRunner
 * @see ProcessRunner
 */
public final class ProcessCommand {

    private final List<String> argv;
    private final String workDir;
    private final Charset charset;
    private final Map<String, String> environment;
    private final byte[] stdin;
    private final Duration timeout;
    private final OutputBudget outputBudget;
    private final OutputRetention outputRetention;
    private final ProcessOutputListener outputListener;

    private ProcessCommand(Builder builder) {
        List<String> arguments = Arrays.asList(builder.argv.toArray(new String[0]));
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("Command argv must not be empty");
        }
        if (arguments.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Command argv must not contain null");
        }
        if (builder.charset == null) {
            throw new NullPointerException("charset must not be null");
        }
        if (builder.timeout != null && (builder.timeout.isZero() || builder.timeout.isNegative())) {
            throw new IllegalArgumentException("Timeout must be positive; use null for no deadline");
        }
        this.argv = List.copyOf(arguments);
        this.workDir = builder.workDir;
        this.charset = builder.charset;
        this.environment = builder.environment == null ? Map.of() : Map.copyOf(builder.environment);
        this.stdin = builder.stdin == null ? new byte[0] : builder.stdin;
        this.timeout = builder.timeout;
        this.outputBudget = builder.outputBudget == null ? OutputBudget.UNLIMITED : builder.outputBudget;
        this.outputRetention = builder.outputRetention == null ? OutputRetention.HEAD : builder.outputRetention;
        this.outputListener = builder.outputListener;
    }

    /**
     * Starts building a command for {@code argv}.
     *
     * @param argv executable and its arguments, never empty
     * @return a builder whose defaults are UTF-8 output decoding, inherited working directory,
     *         empty stdin, no deadline, unlimited retained output and no output listener
     */
    public static Builder builder(List<String> argv) {
        return new Builder(argv);
    }

    /**
     * Starts building a command for the given argv.
     *
     * @param argv executable and its arguments, never empty
     * @return a builder with the defaults documented on {@link #builder(List)}
     */
    public static Builder builder(String... argv) {
        return new Builder(Arrays.asList(argv));
    }

    /** @return the executable and its arguments */
    public List<String> argv() {
        return argv;
    }

    /** @return the working directory, or {@code null} to inherit the caller's working directory */
    public String workDir() {
        return workDir;
    }

    /** @return the charset used to decode the combined stdout/stderr stream */
    public Charset charset() {
        return charset;
    }

    /** @return the bytes written to the child's stdin; never {@code null} and never mutated */
    public byte[] stdin() {
        return stdin;
    }

    /**
     * Returns the variables layered over the inherited environment.
     *
     * <p>The map is a set of overrides, not the child's whole environment: an empty map means the child
     * inherits the caller's environment unchanged.</p>
     *
     * @return the override variables; never {@code null} and never mutated
     */
    public Map<String, String> environment() {
        return environment;
    }

    /** @return the execution deadline, or {@code null} when the command may run until it exits */
    public Duration timeout() {
        return timeout;
    }

    /** @return the number of characters retained from the output, or {@link Long#MAX_VALUE} when token-bounded or unlimited */
    public long maxOutputChars() {
        return outputBudget instanceof OutputBudget.Chars chars ? chars.maxChars() : Long.MAX_VALUE;
    }

    /** @return the output retention budget (character or token based), never {@code null} */
    public OutputBudget outputBudget() {
        return outputBudget;
    }

    /** @return which section of an oversized output is retained, never {@code null} */
    public OutputRetention outputRetention() {
        return outputRetention;
    }

    /** @return the observer that receives decoded chunks while the command runs, or {@code null} */
    public ProcessOutputListener outputListener() {
        return outputListener;
    }

    /** Mutable builder for {@link ProcessCommand}; not thread-safe and not reusable. */
    public static final class Builder {

        private final List<String> argv;
        private String workDir;
        private Charset charset = StandardCharsets.UTF_8;
        private Map<String, String> environment = Map.of();
        private byte[] stdin = new byte[0];
        private Duration timeout;
        private OutputBudget outputBudget = OutputBudget.UNLIMITED;
        private OutputRetention outputRetention = OutputRetention.HEAD;
        private ProcessOutputListener outputListener;

        private Builder(List<String> argv) {
            this.argv = Objects.requireNonNull(argv, "argv must not be null");
        }

        /**
         * @param workDir working directory for the child, or {@code null} to inherit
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
         * @param environment variables layered over the inherited environment, or {@code null} to inherit
         *                    it unchanged
         * @return this builder
         */
        public Builder environment(Map<String, String> environment) {
            this.environment = environment;
            return this;
        }

        /**
         * @param stdin bytes written to the child's stdin before it is closed, or {@code null} for none
         * @return this builder
         */
        public Builder stdin(byte[] stdin) {
            this.stdin = stdin;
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
         * @param outputBudget output retention budget (character or token based), or {@code null} for unlimited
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
         * @param outputListener observer for decoded chunks while the command runs, or {@code null}
         * @return this builder
         */
        public Builder outputListener(ProcessOutputListener outputListener) {
            this.outputListener = outputListener;
            return this;
        }

        /** @return the immutable, validated command */
        public ProcessCommand build() {
            return new ProcessCommand(this);
        }
    }
}
