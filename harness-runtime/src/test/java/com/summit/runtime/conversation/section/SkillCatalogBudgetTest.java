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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The catalog is budgeted instead of counted: the section may spend one percent of the frozen
 * context window, the names are paid for first and what they leave over is split evenly across the
 * listed descriptions.
 */
class SkillCatalogBudgetTest {

    private final SkillCatalogSectionProvider provider = new SkillCatalogSectionProvider();

    @Test
    void spendsOnePercentOfTheWindowAndSplitsTheRemainderAcrossTheListedDescriptions() {
        int introTokens = introOf();
        int nameCost = "\n- a: ".length();
        int perSkill = 20;
        int window = 100 * (introTokens + 3 * nameCost + 3 * perSkill);

        String body = provider.render(sources(
                List.of(skill("a", "x".repeat(500)), skill("b", "y".repeat(500)), skill("c", "z".repeat(500))), window));

        assertTrue(body.contains("\n- a: " + "x".repeat(perSkill)), body);
        assertTrue(body.contains("\n- b: " + "y".repeat(perSkill)), body);
        assertTrue(body.contains("\n- c: " + "z".repeat(perSkill)), body);
        assertTrue(body.length() <= window / 100, "the section stays inside its one-percent ceiling");
    }

    @Test
    void stopsListingAtTheFirstEntryWhoseNameDoesNotFit() {
        int introTokens = introOf();
        int nameCost = "\n- a: ".length();
        int window = 100 * (introTokens + 2 * nameCost + 1);

        String body = provider.render(sources(
                List.of(skill("a", "x"), skill("b", "y"), skill("c", "z")), window));

        assertTrue(body.contains("\n- a\n"), body);
        assertTrue(body.endsWith("\n- b"), body);
        assertFalse(body.contains("- c"), "an entry that does not fit is left out instead of cut: " + body);
    }

    @Test
    void cutsADescriptionAtTheCharacterCeilingWhenTheWindowIsGenerous() {
        String body = provider.render(sources(List.of(skill("a", "x".repeat(400))), 10_000_000));

        assertTrue(body.contains("\n- a: " + "x".repeat(250)), body);
        assertFalse(body.contains("x".repeat(251)), "a generous window does not turn a summary into a paragraph");
    }

    @Test
    void listsNothingWhenTheWindowCannotHoldTheIntro() {
        String body = provider.render(sources(List.of(skill("a", "x")), 1_000));

        assertFalse(body.contains("\n- "), "a window too narrow for the section leaves no room for entries");
    }

    @Test
    void roundsTheShareDownSoTheCeilingHolds() {
        assertEquals(2, new SectionTokenBudget(299, null).share(0.01));
    }

    /** The intro alone, read back from a window that has room for nothing else: one token per character here. */
    private int introOf() {
        return provider.render(sources(List.of(skill("a", "x")), 1_000)).length();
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
