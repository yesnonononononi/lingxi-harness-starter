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
 * The single source of thinking-strength semantics: a preset folds on Anthropic (xhigh means high,
 * minimal means low) while the OpenAI protocol passes it untouched, and a strength no preset names is
 * a custom strength the caller chose — it travels verbatim and is refused only where the endpoint
 * cannot take it.
 *
 * <p>The same rules are consumed by the adapter (which decides what to send) and by the request gate
 * (which decides whether a value is legal), so they are pinned here in the framework rather than
 * re-tested by each caller from its own copy.</p>
 */
class ReasoningEffortPlanTest {

    @Test
    @DisplayName("The OpenAI protocol keeps every preset and every custom strength verbatim")
    void openAiKeepsEveryStrength() {
        assertEquals(List.of("none", "minimal", "low", "medium", "high", "xhigh", "max"),
                ReasoningEffortPlan.distinct(ModelProtocol.OPENAI));
        assertEquals("xhigh", ReasoningEffortPlan.intensity(ModelProtocol.OPENAI, "xhigh"));
        assertEquals("minimal", ReasoningEffortPlan.intensity(ModelProtocol.OPENAI, "minimal"));
        assertEquals("Ultra", ReasoningEffortPlan.intensity(ModelProtocol.OPENAI, "Ultra"),
                "a custom strength is never rewritten");
        assertNull(ReasoningEffortPlan.intensity(ModelProtocol.OPENAI, null), "an unstated strength stays unstated");
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "max", 1024),
                "the server owns the budget on the OpenAI protocol; the framework does not cross-check it");
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "ultra", 32768),
                "a strength no preset names is the caller's choice on an OpenAI-compatible endpoint");
    }

    @Test
    @DisplayName("The protocol alone decides the preset semantics; the model name is never consulted")
    void protocolAloneDecidesThePresetSemantics() {
        // A relay serving a Claude model over the OpenAI protocol keeps every strength: the name proves nothing.
        assertEquals(List.of("none", "minimal", "low", "medium", "high", "xhigh", "max"),
                ReasoningEffortPlan.distinct(ModelProtocol.OPENAI));
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "claude-sonnet-4-5", "max", 4096),
                "a Claude name on the OpenAI protocol must not drag in the Anthropic budget rule");
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "claude-sonnet-4-5", "ultra", 4096),
                "nor the Anthropic custom-strength rule");
        // An Anthropic endpoint holding a renamed model still folds.
        assertEquals("high", ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, "xhigh"));
        assertFalse(ReasoningEffortPlan.distinct(ModelProtocol.ANTHROPIC).contains("xhigh"));
        // An unstated protocol promises nothing, so it takes the strength verbatim.
        assertEquals(ReasoningEffortPlan.distinct(ModelProtocol.OPENAI), ReasoningEffortPlan.distinct(null));
        assertEquals("xhigh", ReasoningEffortPlan.intensity(null, "xhigh"));
    }

    @Test
    @DisplayName("Anthropic folds xhigh into high and minimal into low, and stops listing them")
    void anthropicCollapsesIndistinguishablePresets() {
        for (String model : List.of("claude-3-5-sonnet-20241022", "claude-sonnet-4-5", "claude-sonnet-4-6")) {
            assertEquals("high", ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, "xhigh"), model);
            assertEquals("low", ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, "minimal"), model);
        }
        assertEquals("high", ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, "XHIGH"),
                "a preset named in another case folds the same way");
        // xhigh and minimal make exactly the same request as high and low, so neither is listed.
        assertEquals(List.of("none", "low", "medium", "high", "max"),
                ReasoningEffortPlan.distinct(ModelProtocol.ANTHROPIC));
    }

    @Test
    @DisplayName("Presets name the framework's own vocabulary; anything else is a custom strength")
    void presetsAreTheNamedVocabulary() {
        assertEquals(ReasoningEffortPreset.XHIGH, ReasoningEffortPreset.of("XHIGH"), "preset lookup ignores case");
        assertEquals("xhigh", ReasoningEffortPreset.XHIGH.value());
        assertNull(ReasoningEffortPreset.of("ultra"), "a strength no preset names stays a custom strength");
        assertNull(ReasoningEffortPreset.of(null));
        assertEquals(List.of(ReasoningEffortPreset.NONE, ReasoningEffortPreset.MINIMAL, ReasoningEffortPreset.LOW,
                ReasoningEffortPreset.MEDIUM, ReasoningEffortPreset.HIGH, ReasoningEffortPreset.XHIGH,
                ReasoningEffortPreset.MAX), ReasoningEffortPlan.PRESETS);
    }

    @Test
    @DisplayName("A custom strength travels verbatim, and only where the endpoint takes an effort parameter")
    void aCustomStrengthTravelsVerbatim() {
        assertEquals("ultra", ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, "ultra"));
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-6", "ultra", 4096),
                "an adaptive Claude takes an effort parameter, so a custom strength reaches it");
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, "claude-sonnet-4-5", "ultra", 4096)
                        .contains("ultra"),
                "a manual-thinking Claude derives its budget from a preset and cannot take a custom strength");
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC,
                        "deepseek/deepseek-v4.1-flash", "ultra", 4096) != null,
                "a name the framework cannot classify takes no effort parameter either");
    }

    @Test
    @DisplayName("A strength is one token: blank, whitespace, control characters and overlong values are refused")
    void aStrengthIsOneToken() {
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "", 4096)
                .contains("must state a value"));
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", " ", 4096) != null);
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "two words", 4096)
                .contains("single token"), "a strength is one token, so a space inside it is refused");
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", "high\n", 4096)
                .contains("single token"),
                "a control character may not ride along with a preset name");
        String longest = "x".repeat(ReasoningEffortPlan.MAX_STRENGTH_LENGTH);
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", longest, 4096));
        assertTrue(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", longest + "x", 4096)
                .contains("32"));
        assertNull(ReasoningEffortPlan.invalidReason(ModelProtocol.OPENAI, "gpt-5", null, 4096),
                "an unstated strength states no rule");
    }

    @Test
    @DisplayName("The value rule stands alone, so a caller that stores a strength before it knows the model asks the same one")
    void theValueRuleIsUsableWithoutAModel() {
        assertNull(ReasoningEffortPlan.invalidValueReason(null), "an unstated strength is no malformed value");
        assertNull(ReasoningEffortPlan.invalidValueReason("high"));
        assertNull(ReasoningEffortPlan.invalidValueReason("ultra"), "a custom strength is a well-formed value too");
        assertTrue(ReasoningEffortPlan.invalidValueReason(" ").contains("must state a value"));
        assertTrue(ReasoningEffortPlan.invalidValueReason("two words").contains("single token"));
        assertTrue(ReasoningEffortPlan.invalidValueReason("x".repeat(ReasoningEffortPlan.MAX_STRENGTH_LENGTH + 1))
                .contains("32"));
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
    @DisplayName("Preset and output budget are cross-checked: the thinking budget must stay below the cap")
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
    @DisplayName("Only presets state a thinking budget; none spends none, and a custom strength no budget at all")
    void onlyPresetsStateAThinkingBudget() {
        assertThrows(IllegalArgumentException.class, () -> ReasoningEffortPlan.thinkingBudget("none"));
        assertThrows(IllegalArgumentException.class, () -> ReasoningEffortPlan.thinkingBudget("ultra"));
        assertEquals(1024, ReasoningEffortPlan.thinkingBudget("low"));
        assertEquals(8192, ReasoningEffortPlan.thinkingBudget("XHIGH"));
        assertEquals(1024, ReasoningEffortPlan.thinkingBudget(null), "an unstated level reads as low");
    }
}
