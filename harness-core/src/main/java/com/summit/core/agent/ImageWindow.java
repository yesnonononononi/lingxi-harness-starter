package com.summit.core.agent;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Inline image window of one execution's context: how many images the context may hold before a
 * trim runs, how many of the newest ones survive it, and how many images one tool round may deliver.
 *
 * <p>Same contract as {@link ContextWindow}: the request states it, every component may be left
 * unstated and the compact constructor fills the framework defaults, and impossible combinations are
 * rejected there. The two questions stay separate because keeping fewer images in context is a cost
 * decision, while delivering fewer per round is a different question about the round.</p>
 *
 * @param maxImages        images the context may hold before a trim runs, defaults to
 *                         {@value #DEFAULT_MAX_IMAGES}
 * @param retainImages     newest images surviving a trim, defaults to half of {@code maxImages}
 * @param roundInjectLimit images one tool round may deliver, defaults to
 *                         {@value #DEFAULT_ROUND_INJECT_LIMIT}
 */
@Builder(toBuilder = true)
@Jacksonized
public record ImageWindow(Integer maxImages, Integer retainImages, Integer roundInjectLimit) {

    public static final int DEFAULT_MAX_IMAGES = 15;
    public static final int DEFAULT_ROUND_INJECT_LIMIT = 7;

    /** The framework default window: 15 images held, 7 retained, 7 delivered per round. */
    public static final ImageWindow DEFAULT = new ImageWindow(null, null, null);

    public ImageWindow {
        maxImages = ceiling(maxImages);
        retainImages = retained(maxImages, retainImages);
        roundInjectLimit = roundInjectLimit(roundInjectLimit);
    }

    /**
     * Fills the framework default image ceiling and rejects a non-positive one.
     *
     * <p>Each component is normalized by a private helper instead of inline: the compact
     * constructor is the record's canonical constructor, which mutation testing treats as
     * compiler-generated code and never mutates. The invariants live here so the mutation gate
     * still reaches them.</p>
     */
    private static int ceiling(Integer stated) {
        int value = stated == null ? DEFAULT_MAX_IMAGES : stated;
        if (value <= 0) {
            throw new IllegalArgumentException("Image window maxImages must be positive but was " + value);
        }
        return value;
    }

    /** Fills the framework default retention and rejects a count outside the effective ceiling. */
    private static int retained(int ceiling, Integer stated) {
        // Half of the effective ceiling, so an unstated retention always follows the stated size.
        int value = stated == null ? Math.max(1, ceiling / 2) : stated;
        if (value <= 0 || value > ceiling) {
            throw new IllegalArgumentException("Image window requires 1 <= retainImages <= maxImages but was "
                    + value + "/" + ceiling);
        }
        return value;
    }

    /** Fills the framework default per-round delivery budget and rejects a non-positive one. */
    private static int roundInjectLimit(Integer stated) {
        int value = stated == null ? DEFAULT_ROUND_INJECT_LIMIT : stated;
        if (value <= 0) {
            throw new IllegalArgumentException(
                    "Image window roundInjectLimit must be positive but was " + value);
        }
        return value;
    }
}
