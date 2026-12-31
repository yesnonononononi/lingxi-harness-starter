package com.summit.runtime.skill;

import com.summit.core.skill.SkillFrontMatter;
import org.commonmark.ext.front.matter.YamlFrontMatterExtension;
import org.commonmark.ext.front.matter.YamlFrontMatterVisitor;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link SkillFrontMatter} against the CommonMark front-matter extension on their shared top-level
 * subset.
 *
 * <p>The framework reads headers itself so the core carries no Markdown dependency, and fixes three
 * CommonMark front-matter quirks for real-world {@code SKILL.md} files (folded {@code >}/{@code >-}
 * and chomped {@code |-}/{@code |+} block scalars, indented key-like lines inside block scalars,
 * and nested mappings such as {@code metadata.name} not overwriting top-level fields). Those
 * deliberate fixes are covered directly by {@code SkillFrontMatterTest}; this test keeps the shared
 * top-level shapes pinned so existing headers do not regress.</p>
 */
class SkillFrontMatterAgreementTest {

    /** Well-formed top-level header shapes shared by both parsers. */
    private static final List<String> CORPUS = List.of(
            "---\nname: review\ndescription: Review source\n---\nbody",
            "---\nname: \"quoted\"\ndescription: 'single'\n---",
            "---\nname: ''\n---",
            "---\nname: \"\"\n---",
            "---\nname: \"say \\\"hi\\\" \\\\ done\"\n---",
            "---\nname: dotted\n...\nname: in-the-body",
            "---\nname: dotted with text\n... end\nbody",
            "---\n    name: four spaces\n---",
            "---\nname: block\ndescription: |\n  first line\n   second line\n---",
            "---\nname: listed\ndescription:\n  - first summary\n  - second summary\n---",
            "---\nname: first\nname: second\n---",
            "---\nname:\n---",
            "# heading\nname: in-the-body",
            "---\r\nname: crlf\r\ndescription: carried\r\n---\r\n",
            "---\ntitle: a title\nname: named\nlicense: MIT\n---",
            "--- yaml\nname: flagged opening\n---",
            "---\nname: closed\n---   \nbody",
            "---\nname: closed with text\n--- trailing\n",
            "---\ndescription: no name declared\n---");

    @Test
    void readsTheSameNameAndSummaryAsTheCommonMarkExtension() {
        for (String content : CORPUS) {
            Map<String, List<String>> expected = commonMarkFields(content);
            SkillFrontMatter.Fields actual = SkillFrontMatter.parse(content);

            assertEquals(first(expected.get("name")), actual.name(), "name of: " + content);
            assertEquals(first(expected.get("description")), actual.description(), "description of: " + content);
        }
    }

    private static Map<String, List<String>> commonMarkFields(String content) {
        YamlFrontMatterVisitor visitor = new YamlFrontMatterVisitor();
        Parser.builder().extensions(List.of(YamlFrontMatterExtension.create())).build()
                .parse(content).accept(visitor);
        return visitor.getData();
    }

    private static String first(List<String> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }
}
