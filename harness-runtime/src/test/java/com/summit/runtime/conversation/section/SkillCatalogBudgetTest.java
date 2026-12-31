package com.summit.runtime.conversation.section;

import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.message.Message;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.core.tool.ToolDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The catalog is budgeted instead of counted: the section may spend one percent of the frozen
 * context window, an entry is listed only when its name and a readable part of its summary fit, and
 * the tokens the short summaries leave over flow on to the long ones.
 */
class SkillCatalogBudgetTest {

    private final SkillCatalogSectionProvider provider = new SkillCatalogSectionProvider();

    @Test
    void spendsOnePercentOfTheWindowAndSplitsTheRemainderAcrossTheListedDescriptions() {
        int perSkill = 20;
        int window = 100 * (introTokens() + 3 * nameCost("a") + 3 * perSkill);

        String body = provider.render(sources(
                List.of(skill("a", "x".repeat(500)), skill("b", "y".repeat(500)), skill("c", "z".repeat(500))), window));

        assertTrue(body.contains("\n- a: " + "x".repeat(perSkill)), body);
        assertTrue(body.contains("\n- b: " + "y".repeat(perSkill)), body);
        assertTrue(body.contains("\n- c: " + "z".repeat(perSkill)), body);
        assertTrue(body.length() <= window / 100, "the section stays inside its one-percent ceiling");
    }

    @Test
    void stopsListingAtTheFirstEntryThatCannotPayForItsNameAndSummary() {
        int entryCost = nameCost("a") + SkillCatalogSectionProvider.MIN_DESCRIPTION_TOKENS;
        int window = 100 * (introTokens() + 2 * entryCost);

        String body = provider.render(sources(List.of(
                skill("a", "x".repeat(400)), skill("b", "y".repeat(400)), skill("c", "z".repeat(400))), window));

        assertTrue(body.contains("\n- a: " + "x".repeat(SkillCatalogSectionProvider.MIN_DESCRIPTION_TOKENS)), body);
        assertTrue(body.contains("\n- b: " + "y".repeat(SkillCatalogSectionProvider.MIN_DESCRIPTION_TOKENS)), body);
        assertFalse(body.contains("- c"), "an entry that cannot reserve a readable summary is left out: " + body);
    }

    @Test
    void paysAShortSummaryOnlyWhatItDeclares() {
        int window = 100 * (introTokens() + nameCost("a") + 1);

        String body = provider.render(sources(List.of(skill("a", "x"), skill("b", "y")), window));

        assertTrue(body.contains("\n- a: x"), body);
        assertFalse(body.contains("- b"), "the reserve is what the summary costs, not the floor: " + body);
    }

    @Test
    void flowsTheBudgetAShortSummaryDoesNotUseOnToTheLongerOnes() {
        int pool = 40;
        int window = 100 * (introTokens() + 2 * nameCost("a") + pool);

        String body = provider.render(sources(
                List.of(skill("a", "short"), skill("b", "y".repeat(400))), window));

        assertTrue(body.contains("\n- a: short"), "a short summary keeps its full text: " + body);
        assertTrue(body.contains("\n- b: " + "y".repeat(35)),
                "the tokens it did not use go to the longer summary: " + body);
    }

    @Test
    void cutsADescriptionAtTheCharacterCeilingWhenTheWindowIsGenerous() {
        String body = provider.render(sources(List.of(skill("a", "x".repeat(400))), 10_000_000));

        assertTrue(body.contains("\n- a: " + "x".repeat(250)), body);
        assertFalse(body.contains("x".repeat(251)), "a generous window does not turn a summary into a paragraph");
    }

    @Test
    void rendersNothingWhenTheWindowCannotHoldTheIntroAndOneEntry() {
        int tooNarrowForTheIntro = 1_000;
        int tooNarrowForAnEntry = 100 * (introTokens() + nameCost("a")
                + SkillCatalogSectionProvider.MIN_DESCRIPTION_TOKENS - 1);

        assertNull(provider.render(sources(List.of(skill("a", "x")), tooNarrowForTheIntro)),
                "a section that cannot afford its intro promises a catalog it never prints");
        assertNull(provider.render(sources(List.of(skill("a", "x".repeat(400))), tooNarrowForAnEntry)),
                "no entry can reserve a readable summary, so there is nothing to list");
    }

    @Test
    void roundsTheShareDownSoTheCeilingHolds() {
        assertEquals(2, new SectionTokenBudget(299, null).share(0.01));
    }

    @Test
    void refusesAShareOutsideTheWindow() {
        SectionTokenBudget budget = new SectionTokenBudget(1_000, null);

        assertThrows(IllegalArgumentException.class, () -> budget.share(0));
        assertThrows(IllegalArgumentException.class, () -> budget.share(-0.5));
        assertThrows(IllegalArgumentException.class, () -> budget.share(1.5));
        assertThrows(IllegalArgumentException.class, () -> budget.share(Double.NaN));
    }

    /** The intro the provider pays for before any entry: one token per character in this test. */
    private int introTokens() {
        return SkillCatalogSectionProvider.INTRO.length();
    }

    /** What one entry's printed name costs here: the line break, the marker, the name and the separator. */
    private static int nameCost(String name) {
        return ("\n- " + name + ": ").length();
    }

    private static SkillResume skill(String name, String description) {
        return new SkillResume(name, description, "/skills/" + name + "/SKILL.md");
    }

    private static ContextSectionSources sources(List<SkillResume> skills, int windowTokens) {
        return new ContextSectionSources(null, McpToolScope.EMPTY, skills, null, null, null,
                new SectionTokenBudget(windowTokens, perCharacter()));
    }

    /** One token per character, so a ceiling in tokens is a ceiling in characters the test can count. */
    private static Tokenizer perCharacter() {
        return new Tokenizer() {
            @Override
            public int countText(String text) {
                return text == null ? 0 : text.length();
            }

            @Override
            public int count(List<Message> messages) {
                return 0;
            }

            @Override
            public String truncate(String output, int maxOutput) {
                return output.length() <= maxOutput ? output : output.substring(0, Math.max(maxOutput, 0));
            }

            @Override
            public double calcCurrentTokenRatio(List<Message> messages, List<ToolDefinition<?>> tools, int maxTokens) {
                return 0;
            }

            @Override
            public ContextUsageMetric usage(List<Message> messages, List<ToolDefinition<?>> tools, Integer maxTokens) {
                return null;
            }
        };
    }
}
