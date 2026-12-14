package com.summit.core.runtime;

import java.util.Objects;

/**
 * Policy deciding which characters of a command's output are retained when the stream exceeds
 * {@link ProcessCommand#maxOutputChars()}.
 */
public record OutputRetention(Mode mode, double headRatio) {

    /** Default fraction of the retained budget dedicated to the output prefix in {@link Mode#HEAD_TAIL}. */
    public static final double DEFAULT_HEAD_RATIO = 0.2d;

    /** Retains only the prefix of the command output. */
    public static final OutputRetention HEAD = new OutputRetention(Mode.HEAD, 1.0d);

    /** Retains only the suffix of the command output. */
    public static final OutputRetention TAIL = new OutputRetention(Mode.TAIL, 0.0d);

    public enum Mode {
        HEAD,
        TAIL,
        HEAD_TAIL
    }

    public OutputRetention {
        Objects.requireNonNull(mode, "mode must not be null");
        if (mode == Mode.HEAD_TAIL && (!Double.isFinite(headRatio) || headRatio <= 0.0d || headRatio >= 1.0d)) {
            throw new IllegalArgumentException("headRatio for HEAD_TAIL must be strictly between 0 and 1: " + headRatio);
        }
    }

    public static OutputRetention head() {
        return HEAD;
    }

    public static OutputRetention tail() {
        return TAIL;
    }

    public static OutputRetention headAndTail() {
        return headAndTail(DEFAULT_HEAD_RATIO);
    }

    public static OutputRetention headAndTail(double headRatio) {
        return new OutputRetention(Mode.HEAD_TAIL, headRatio);
    }
}
