package com.summit.core.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The inline image window of one execution: an unstated component falls back to the framework
 * default, and the retained count is derived from the effective maximum unless stated explicitly.
 */
class ImageWindowTest {

    @Test
    void anUnstatedWindowFallsBackToTheFrameworkDefaults() {
        ImageWindow window = new ImageWindow(null, null, null);

        assertEquals(ImageWindow.DEFAULT_MAX_IMAGES, window.maxImages());
        assertEquals(15, window.maxImages());
        assertEquals(7, window.retainImages(), "the retained count is half the effective maximum");
        assertEquals(ImageWindow.DEFAULT_ROUND_INJECT_LIMIT, window.roundInjectLimit());
        assertEquals(7, window.roundInjectLimit());
        assertEquals(ImageWindow.DEFAULT, window);

        assertEquals(ImageWindow.DEFAULT, ImageWindow.builder().build());
    }

    @Test
    void theRetainedCountDerivesFromTheEffectiveMaximum() {
        assertEquals(2, ImageWindow.builder().maxImages(4).retainImages(null).build().retainImages());
        assertEquals(3, ImageWindow.builder().maxImages(6).retainImages(null).build().retainImages());
        assertEquals(1, ImageWindow.builder().maxImages(1).retainImages(null).build().retainImages(),
                "a single-image window still retains that one image instead of deriving zero");
        assertEquals(1, ImageWindow.builder().maxImages(2).build().retainImages());
    }

    @Test
    void aStatedRetainedCountOverridesTheDerivedOne() {
        ImageWindow window = ImageWindow.builder().maxImages(15).retainImages(10).build();

        assertEquals(15, window.maxImages());
        assertEquals(10, window.retainImages());
        assertEquals(ImageWindow.DEFAULT_ROUND_INJECT_LIMIT, window.roundInjectLimit());
    }

    @Test
    void thePerRoundBudgetIsIndependentFromTheContextWindow() {
        ImageWindow window = ImageWindow.builder().maxImages(2).roundInjectLimit(1).build();

        assertEquals(2, window.maxImages());
        assertEquals(1, window.retainImages());
        assertEquals(1, window.roundInjectLimit());

        assertEquals(ImageWindow.DEFAULT_ROUND_INJECT_LIMIT,
                ImageWindow.builder().maxImages(6).build().roundInjectLimit(),
                "the per-round budget must not be derived from the context window");
    }

    @Test
    void toBuilderKeepsTheRetainedCountItWasBuiltWith() {
        ImageWindow stated = ImageWindow.builder().maxImages(4).build();
        ImageWindow widened = stated.toBuilder().maxImages(10).build();

        assertEquals(10, widened.maxImages());
        assertEquals(2, widened.retainImages(), "the derived count is a stated value from then on");
        assertEquals(ImageWindow.DEFAULT_ROUND_INJECT_LIMIT, widened.roundInjectLimit());
    }

    @Test
    void aNonPositiveMaximumIsRejectedAtConstruction() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> ImageWindow.builder().maxImages(0).build());
        assertTrue(zero.getMessage().contains("maxImages must be positive"), zero.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new ImageWindow(-4, null, null));
    }

    @Test
    void aRetainedCountOutsideTheWindowIsRejectedAtConstruction() {
        IllegalArgumentException aboveMaximum = assertThrows(IllegalArgumentException.class,
                () -> new ImageWindow(4, 5, null));
        assertTrue(aboveMaximum.getMessage().contains("retainImages"), aboveMaximum.getMessage());

        IllegalArgumentException aloneAboveDefaultMaximum = assertThrows(IllegalArgumentException.class,
                () -> ImageWindow.builder().retainImages(20).build());
        assertTrue(aloneAboveDefaultMaximum.getMessage().contains("20"), aloneAboveDefaultMaximum.getMessage());

        assertThrows(IllegalArgumentException.class, () -> new ImageWindow(4, 0, null));
        assertThrows(IllegalArgumentException.class, () -> ImageWindow.builder().retainImages(-1).build());
    }

    @Test
    void aNonPositiveRoundInjectLimitIsRejectedAtConstruction() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> new ImageWindow(4, 2, 0));
        assertTrue(zero.getMessage().contains("roundInjectLimit"), zero.getMessage());

        assertThrows(IllegalArgumentException.class, () -> ImageWindow.builder().roundInjectLimit(-2).build());
    }
}
