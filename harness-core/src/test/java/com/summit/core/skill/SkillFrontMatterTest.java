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
    void acceptsFieldsIndentedUpToThreeSpaces() {
        assertEquals("indented", SkillFrontMatter.parse("---\n   name: indented\n---").name());
        assertNull(SkillFrontMatter.parse("---\n    name: too-deep\n---").name(),
                "four spaces is not a field: the block declares no name then");
    }

    @Test
    void unquotesYamlScalars() {
        assertEquals("it's quoted", SkillFrontMatter.parse("---\nname: 'it''s quoted'\n---").name());
        assertEquals("say \"hi\" \\ bye",
                SkillFrontMatter.parse("---\nname: \"say \\\"hi\\\" \\\\ bye\"\n---").name());
    }

    @Test
    void joinsABlockValueIntoTheOneValueItDeclared() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse(
                "---\nname: block\ndescription: |\n  first line\n   second line\n---");

        assertEquals("first line\nsecond line", fields.description());
    }

    @Test
    void takesTheFirstItemOfAListValue() {
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse(
                "---\nname: listed\ndescription:\n  - first summary\n  - second summary\n---");

        assertEquals("first summary", fields.description());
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
        assertEquals("unclosed", SkillFrontMatter.parse("---\nname: unclosed\ndescription: still here").name());
    }
}
