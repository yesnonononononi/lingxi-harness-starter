package com.summit.core.skill;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The front matter a {@code SKILL.md} declares its name and summary in.
 *
 * <p>The catalog publishes the name this reads and {@code read_skill} looks that same name up, so
 * both sides go through one parser: two readers of the same file would drift, and a Skill whose
 * name the catalog prints but the reader cannot find is listed yet unreachable.</p>
 *
 * <p>The accepted shape is the YAML subset the CommonMark front-matter extension understands,
 * written out here so the core needs no Markdown dependency: the block opens on the first line
 * when that line is exactly three dashes, closes on {@code ---} or {@code ...}, and every field
 * inside is {@code key: value} indented by up to three spaces. Quoted values follow YAML flow
 * scalars ({@code ''} inside single quotes, {@code \"} and {@code \\} inside double quotes); a
 * {@code |} value collects the lines below it; a list value collects its {@code - } items. A key
 * repeated inside one block keeps the value written last. A byte order mark in front of the
 * opening dashes is skipped rather than read as part of it.</p>
 *
 * <p>A file that declares no such block, or declares it without a name, yields no name — the
 * caller decides what that means (the loader leaves the Skill out of the catalog).</p>
 */
public final class SkillFrontMatter {

    /** The opening dashes: exactly three, optionally followed by spaces and trailing text. */
    private static final Pattern BEGIN = Pattern.compile("^-{3}(\\s.*)?$");

    /** The closing dashes or dots. */
    private static final Pattern END = Pattern.compile("^(-{3}|\\.{3})(\\s.*)?$");

    /** One {@code key: value} line, indented by at most three spaces. */
    private static final Pattern FIELD = Pattern.compile("^[ ]{0,3}([A-Za-z0-9._-]+):\\s*(.*)$");

    /** One item of a list value. */
    private static final Pattern LIST_ITEM = Pattern.compile("^ +-\\s*(.*)$");

    /** The value that starts a block collecting the lines below it. */
    private static final String LITERAL_MARK = "|";

    private static final String NAME = "name";

    private static final String DESCRIPTION = "description";

    private SkillFrontMatter() {
    }

    /**
     * The two fields the framework reads from a {@code SKILL.md}.
     *
     * @param name        the declared Skill name, or {@code null} when the file declares none
     * @param description the declared summary, or {@code null} when the file declares none
     */
    public record Fields(String name, String description) {
    }

    /**
     * Reads the name and description out of a {@code SKILL.md}'s front matter.
     *
     * @param content the whole file; {@code null} and a file without front matter both yield no fields
     * @return the declared fields, each {@code null} when absent or empty
     */
    public static Fields parse(String content) {
        Map<String, List<String>> fields = fieldsOf(content);
        return new Fields(first(fields.get(NAME)), first(fields.get(DESCRIPTION)));
    }

    /** Every field of the block, keyed by its name; empty when the file declares no block. */
    private static Map<String, List<String>> fieldsOf(String content) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        if (content == null) {
            return fields;
        }
        String[] lines = normalise(content).split("\n", -1);
        if (lines.length == 0 || !BEGIN.matcher(lines[0]).matches()) {
            return fields;
        }
        String key = null;
        List<String> values = new ArrayList<>();
        boolean literal = false;
        for (int index = 1; index < lines.length; index++) {
            String line = lines[index];
            if (END.matcher(line).matches()) {
                put(fields, key, values);
                return fields;
            }
            Matcher field = FIELD.matcher(line);
            if (field.matches()) {
                put(fields, key, values);
                key = field.group(1);
                values = new ArrayList<>();
                literal = LITERAL_MARK.equals(field.group(2));
                if (!literal && !field.group(2).isEmpty()) {
                    values.add(scalar(field.group(2)));
                }
                continue;
            }
            if (literal) {
                // A block value joins its lines into the one value it started, like YAML does.
                String text = line.trim();
                if (values.isEmpty()) {
                    values.add(text);
                } else {
                    values.set(0, values.get(0) + "\n" + text);
                }
                continue;
            }
            Matcher item = LIST_ITEM.matcher(line);
            if (item.matches()) {
                values.add(scalar(item.group(1)));
            }
        }
        // A block that never closes still declared what it read, so the fields collected so far stand.
        put(fields, key, values);
        return fields;
    }

    private static void put(Map<String, List<String>> fields, String key, List<String> values) {
        if (key != null) {
            fields.put(key, values);
        }
    }

    private static String first(List<String> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    /** Line endings folded to {@code \n} and a leading byte order mark dropped. */
    private static String normalise(String content) {
        String unified = content.replace("\r\n", "\n").replace('\r', '\n');
        return unified.startsWith("\uFEFF") ? unified.substring(1) : unified;
    }

    /** One scalar with its quotes stripped, following YAML flow scalars. */
    private static String scalar(String value) {
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return value;
    }
}
