package com.summit.core.tool;

import java.util.Objects;

/**
 * Declarative output truncation policy bound to a {@link ToolDefinition}.
 */
public record OutputTruncation(OutputTruncationMode mode, double headRatio) {

    /** Default prefix share when {@link OutputTruncationMode#HEAD_TAIL} is selected. */
    public static final double DEFAULT_HEAD_RATIO = 0.2d;

    /** Keeps only the output prefix up to the tool's token budget. */
    public static final OutputTruncation HEAD = new OutputTruncation(OutputTruncationMode.HEAD, 1.0d);

    /** Keeps only the output suffix up to the tool's token budget. */
    public static final OutputTruncation TAIL = new OutputTruncation(OutputTruncationMode.TAIL, 0.0d);

    /** Keeps 20% prefix and 80% suffix within the tool's token budget. */
    public static final OutputTruncation HEAD_TAIL = headAndTail(DEFAULT_HEAD_RATIO);

    public OutputTruncation {
        Objects.requireNonNull(mode, "mode must not be null");
        if (mode == OutputTruncationMode.HEAD_TAIL
                && (!Double.isFinite(headRatio) || headRatio <= 0.0d || headRatio >= 1.0d)) {
            throw new IllegalArgumentException("headRatio for HEAD_TAIL must be strictly between 0 and 1: " + headRatio);
        }
    }

    public static OutputTruncation head() {
        return HEAD;
    }

    public static OutputTruncation tail() {
        return TAIL;
    }

    public static OutputTruncation headAndTail() {
        return HEAD_TAIL;
    }

    public static OutputTruncation headAndTail(double headRatio) {
        return new OutputTruncation(OutputTruncationMode.HEAD_TAIL, headRatio);
    }
}
