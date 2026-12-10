package com.summit.runtime.context;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The vision flag as the loop sees it.
 *
 * <p>Direct builder users construct a context without a resolved model configuration, so the unstated
 * case has to read as "the model can see" — the opposite default would silently downgrade every
 * injected tool image to a line of text for callers that never heard of the flag. The rule itself is
 * shared with {@code ModelConfig}, so this test guards the wiring, not a second copy of the logic.</p>
 */
class RuntimeContextVisionTest {

    @Test
    void anUnstatedCapabilityReadsAsSupported() {
        assertTrue(RuntimeContext.builder().build().modelVisionSupported());
        assertTrue(RuntimeContext.builder().modelSupportsVision(null).build().modelVisionSupported());
    }

    @Test
    void aDeclaredRefusalIsHonoured() {
        assertFalse(RuntimeContext.builder().modelSupportsVision(false).build().modelVisionSupported());
        assertTrue(RuntimeContext.builder().modelSupportsVision(true).build().modelVisionSupported());
    }
}
