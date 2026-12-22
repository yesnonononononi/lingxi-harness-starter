package com.summit.core.conf;

import com.summit.core.model.ModelProtocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The single source of tier semantics: on Anthropic xhigh/minimal mean high/low, while the OpenAI
 * protocol passes the level through untouched.
 *
 * <p>The same rules are consumed by the adapter (which decides what to send) and by the business
 * layer (which decides how many levels the UI offers and whether a configuration is legal), so they
 * are pinned here in the framework rather than re-tested by each caller from its own copy.</p>
 */
class ReasoningEffortPlanTest {

    @Test
    @DisplayName("The OpenAI protocol keeps every level verbatim")
    void openAiKeepsEveryLevel() {
        assertEquals(ReasoningEffortPlan.LEVELS, ReasoningEffortPlan.distinct(ModelProtocol.OPENAI));
        assertEquals("xhigh", ReasoningEffortPlan.canonical(ModelProtocol.OPENAI, "xhigh"));
        assertEquals("minimal", ReasoningEffortPlan.canonical(ModelProtocol.OPENAI, "minimal"));
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "max", 1024),
                "the server owns the budget on the OpenAI protocol; the framework does not cross-check it");
    }

    @Test
    @DisplayName("The protocol alone decides the tier semantics; the model name is never consulted")
    void protocolAloneDecidesTheTierSemantics() {
        // A relay serving a Claude model over the OpenAI protocol keeps every level: the name proves nothing.
        assertEquals(ReasoningEffortPlan.LEVELS, ReasoningEffortPlan.distinct(ModelProtocol.OPENAI));
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "claude-sonnet-4-5", "max", 4096),
                "a Claude name on the OpenAI protocol must not drag in the Anthropic budget rule");
        // An Anthropic endpoint holding a renamed model still folds.
        assertEquals("high", ReasoningEffortPlan.canonical(ModelProtocol.ANTHROPIC, "xhigh"));
        assertFalse(ReasoningEffortPlan.distinct(ModelProtocol.ANTHROPIC).contains("xhigh"));
        // An unstated protocol promises nothing, so it takes the level verbatim.
        assertEquals(ReasoningEffortPlan.LEVELS, ReasoningEffortPlan.distinct(null));
        assertEquals("xhigh", ReasoningEffortPlan.canonical(null, "xhigh"));
    }

    @Test
    @DisplayName("Anthropic folds xhigh into high and minimal into low, and stops listing them")
    void anthropicCollapsesIndistinguishableLevels() {
        for (String model : List.of("claude-3-5-sonnet-20241022", "claude-sonnet-4-5", "claude-sonnet-4-6")) {
            assertEquals("high", ReasoningEffortPlan.canonical(ModelProtocol.ANTHROPIC, "xhigh"), model);
            assertEquals("low", ReasoningEffortPlan.canonical(ModelProtocol.ANTHROPIC, "minimal"), model);
        }
        // xhigh and minimal make exactly the same request as high and low, so neither is listed.
        assertEquals(List.of("none", "low", "medium", "high", "max"),
                ReasoningEffortPlan.distinct(ModelProtocol.ANTHROPIC));
    }

    @Test
    @DisplayName("Manual thinking detection and the Opus 4.5 exception")
    void manualThinkingDetection() {
        assertTrue(ReasoningEffortPlan.manualThinking("claude-3-5-haiku-latest"));
        assertTrue(ReasoningEffortPlan.manualThinking("claude-sonnet-4-5"));
        assertTrue(ReasoningEffortPlan.manualThinking("claude-opus-4-1-20250805"));
        assertFalse(ReasoningEffortPlan.manualThinking("claude-sonnet-4-6"), "4.6 uses adaptive thinking");
        assertFalse(ReasoningEffortPlan.manualThinking("gpt-5"));
        assertTrue(ReasoningEffortPlan.supportsNativeEffort("claude-opus-4-5"));
        assertTrue(ReasoningEffortPlan.supportsNativeEffort("claude-opus-4-5-20251101"),
                "a dated snapshot of the same tier and generation");
        assertFalse(ReasoningEffortPlan.supportsNativeEffort("claude-sonnet-4-5"));
        assertFalse(ReasoningEffortPlan.supportsNativeEffort("claude-opus-4-1-20250805"),
                "an older Opus of the same tier takes no effort parameter");
    }

    @Test
    @DisplayName("adaptive thinking needs a readable Claude version, otherwise nothing is sent")
    void adaptiveThinkingRequiresARecognisableModelName() {
        assertTrue(ReasoningEffortPlan.adaptiveThinking("claude-sonnet-4-6"));
        assertTrue(ReasoningEffortPlan.adaptiveThinking("claude-opus-4-7"), "a newer minor is still adaptive");
        assertTrue(ReasoningEffortPlan.adaptiveThinking("claude-5-opus-20260101"), "the older naming reads too");
        assertFalse(ReasoningEffortPlan.adaptiveThinking("claude-sonnet-4-5"), "4.5 takes a manual budget");
        assertFalse(ReasoningEffortPlan.adaptiveThinking("claude-3-5-sonnet-20241022"), "3.x takes a manual budget");
        assertFalse(ReasoningEffortPlan.adaptiveThinking("claude-3-opus-20240229"),
                "a name without a minor is not the adaptive generation");
        // Nothing at all for a name we cannot read: a relay alias, a typo, an OpenAI model.
        assertFalse(ReasoningEffortPlan.adaptiveThinking(null));
        assertFalse(ReasoningEffortPlan.adaptiveThinking("claude"));
        assertFalse(ReasoningEffortPlan.adaptiveThinking("deepseek/deepseek-v4.1-flash"));
        assertFalse(ReasoningEffortPlan.adaptiveThinking("gpt-5"));
        // Claiming native effort would send output_config along with it.
        assertFalse(ReasoningEffortPlan.supportsNativeEffort(null));
        assertFalse(ReasoningEffortPlan.supportsNativeEffort("gpt-5"));
        assertTrue(ReasoningEffortPlan.supportsNativeEffort("claude-sonnet-4-6"));
    }

    @Test
    @DisplayName("Level and output budget are cross-checked: the thinking budget must stay below the cap")
    void effortAndOutputBudgetAreCrossChecked() {
        // Only manual-thinking models are subject to this rule.
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "max", 32768));
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "max", 4096)
                        .contains("16384"),
                "the message must state both the budget and the cap");
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "low", 1024) != null,
                "a budget of 1024 is not below a cap of 1024 and must be rejected, "
                        + "instead of surfacing as an English exception when the model is built");
        // "none" switches thinking off, so it spends no budget.
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "none", 512));
        // An adaptive model carries no budget, so the cap cannot bind.
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-6", "max", 4096));
        // An unknown level names the offending value.
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "ultra", 32768).contains("ultra"));
        assertEquals(List.of("none"), ReasoningEffortPlan.usable(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", 1024));
    }

    @Test
    @DisplayName("An unstated output limit reads as the default on both sides of the budget rule")
    void unstatedOutputLimitUsesTheSharedDefault() {
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "max", null),
                "an unstated limit is the default limit, not a skipped rule");
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "max", 1024) != null,
                "a limit too small to hold the smallest budget is still refused");
    }

    @Test
    @DisplayName("Level none spends no budget: asking for one is a configuration error")
    void noneHasNoThinkingBudget() {
        assertThrows(IllegalArgumentException.class, () -> ReasoningEffortPlan.thinkingBudget("none"));
        assertEquals(1024, ReasoningEffortPlan.thinkingBudget("low"));
        assertEquals(1024, ReasoningEffortPlan.thinkingBudget(null), "an unstated level reads as low");
    }
}
