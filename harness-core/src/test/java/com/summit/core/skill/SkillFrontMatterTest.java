package com.summit.core.skill;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The one reader of a {@code SKILL.md} header: the catalog publishes what it returns and
 * {@code read_skill} looks the same name up, so the shapes it accepts are the ones a Skill can
 * rely on.
 */
class SkillFrontMatterTest {

    @Test
    void readsTheNameAndSummaryOfTheBlock() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse(
                "---\nname: code-review\ndescription: Review source before it merges\n---\n\n# Body\nname: not-a-name");

        assertEquals("code-review", fields.name());
        assertEquals("Review source before it merges", fields.description());
    }

    @Test
    void closesOnDotsAsWellAsDashes() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse("---\nname: dotted\n...\nname: in-the-body");

        assertEquals("dotted", fields.name(), "the block ends at the first closing marker, dots included");
    }

    @Test
    void ignoresIndentedKeysInsideNestedMappings() {
        SkillFrontMatter.Fields nested = SkillFrontMatter.parse(
                "---\nname: my-skill\ndescription: top summary\nmetadata:\n  name: acme-team\n  description: nested\n---");

        assertEquals("my-skill", nested.name(), "a nested metadata.name must not overwrite the top-level name");
        assertEquals("top summary", nested.description(), "a nested description must not overwrite the top-level one");
        assertNull(SkillFrontMatter.parse("---\n  name: indented\n---").name(),
                "only column-zero keys declare top-level fields");
        assertNull(SkillFrontMatter.parse("---\nmetadata:\n  name: nested-only\n---").name(),
                "a nested name alone does not declare a Skill name");
    }

    @Test
    void unquotesYamlScalars() {
        assertEquals("it's quoted", SkillFrontMatter.parse("---\nname: 'it''s quoted'\n---").name());
        assertEquals("say \"hi\" \\ bye",
                SkillFrontMatter.parse("---\nname: \"say \\\"hi\\\" \\\\ bye\"\n---").name());
        assertEquals("spaced   ", SkillFrontMatter.parse("---\nname: \"spaced   \"   \n---").name());
        assertEquals("trimmed", SkillFrontMatter.parse("---\nname: trimmed   \n---").name());
    }

    @Test
    void unquotesAnEmptyQuotedScalarToAnEmptyValue() {
        assertEquals("", SkillFrontMatter.parse("---\nname: ''\n---").name());
        assertEquals("", SkillFrontMatter.parse("---\nname: \"\"\n---").name());
    }

    @Test
    void joinsLiteralBlockScalarsAndKeepsIndentedColonLinesInsideTheBlock() {
        SkillFrontMatter.Fields literal = SkillFrontMatter.parse(
                "---\nname: block\ndescription: |\n  first line\n  Example: \"make a deck\"\n\n  second paragraph\nlicense: MIT\n---");

        assertEquals("block", literal.name());
        assertEquals("first line\nExample: \"make a deck\"\n\nsecond paragraph", literal.description(),
                "indented key-like lines and blank lines inside a literal block belong to the description");

        assertEquals("line one\nline two", SkillFrontMatter.parse(
                "---\nname: strip\ndescription: |-\n  line one\n  line two\n\n---").description());
        assertEquals("line one\nline two", SkillFrontMatter.parse(
                "---\nname: keep\ndescription: |+\n  line one\n  line two\n---").description());
    }

    @Test
    void foldsFoldedBlockScalarsAcrossLinesAndPreservesParagraphBreaks() {
        SkillFrontMatter.Fields folded = SkillFrontMatter.parse(
                "---\nname: claude-design\ndescription: >-\n  Produce thoughtful,\n  high-fidelity design.\n  Note: keep colons intact.\n\n  Enforces fact verification.\n---");

        assertEquals("claude-design", folded.name());
        assertEquals("Produce thoughtful, high-fidelity design. Note: keep colons intact.\nEnforces fact verification.",
                folded.description());

        assertEquals("plain folded summary", SkillFrontMatter.parse(
                "---\nname: plain\ndescription: >\n  plain folded\n  summary\n---").description());
        assertEquals("keep folded summary", SkillFrontMatter.parse(
                "---\nname: keep-folded\ndescription: >+\n  keep folded\n  summary\n---").description());
    }

    @Test
    void takesTheFirstItemOfAListValue() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse(
                "---\nname: listed\ndescription:\n  - first summary\n  - second summary\n---");

        assertEquals("first summary", fields.description());
    }

    @Test
    void keepsReadingListItemsUntilIndentedContentEndsThem() {
        assertEquals("first item", SkillFrontMatter.parse(
                "---\nname: listed\ndescription:\n   \n  - first item\n---").description(),
                "a blank line — even one carrying spaces — does not end the list");
        assertEquals("first item", SkillFrontMatter.parse(
                "---\nname: listed\ndescription:\n# a comment\n  - first item\n---").description(),
                "only indented non-list content ends the list, as in a nested mapping");
    }

    @Test
    void anEmptyBlockScalarDeclaresNoSummary() {
        assertNull(SkillFrontMatter.parse("---\nname: block\ndescription: |\n---").description(),
                "a block scalar with no lines declares nothing, not an empty string");
    }

    @Test
    void keepsTheValueWrittenLastForARepeatedKey() {
        assertEquals("second", SkillFrontMatter.parse("---\nname: first\nname: second\n---").name());
    }

    @Test
    void declaresNothingWithoutABlockOrWithoutAValue() {
        assertNull(SkillFrontMatter.parse("# No metadata\nname: in-the-body").name());
        assertNull(SkillFrontMatter.parse("---\nname:\n---").name(), "an empty value declares no name");
        assertNull(SkillFrontMatter.parse("---\ndescription: no name at all\n---").name());
        assertNull(SkillFrontMatter.parse(null).name());
        assertNull(SkillFrontMatter.parse("").name());
    }

    @Test
    void skipsAByteOrderMarkAndReadsCrlfFiles() {
        assertEquals("bom", SkillFrontMatter.parse("\uFEFF---\r\nname: bom\r\n---\r\n").name());
    }

    @Test
    void answersWithWhatAnUnclosedBlockDeclared() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse("---\nname: unclosed\ndescription: still here");

        assertEquals("unclosed", fields.name());
        assertEquals("still here", fields.description(), "the field written without a closing marker still counts");
        assertEquals("line one\nline two", SkillFrontMatter.parse(
                "---\nname: block\ndescription: |\n  line one\n  line two").description(),
                "a block scalar that never meets its closing marker still answers with what it read");
    }
}
