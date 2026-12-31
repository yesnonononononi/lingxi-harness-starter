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
 * <p>The accepted shape is the YAML front-matter subset used by Skill headers, written out here so
 * the core needs no Markdown or YAML dependency: the block opens on the first line when that line
 * is exactly three dashes, closes on {@code ---} or {@code ...}, and only column-zero
 * {@code key: value} lines declare top-level fields — indented keys inside nested blocks such as
 * {@code metadata:} are skipped instead of overwriting top-level fields. Quoted values follow YAML
 * flow scalars ({@code ''} inside single quotes, {@code \"} and {@code \\} inside double quotes);
 * literal ({@code |}, {@code |-}, {@code |+}) and folded ({@code >}, {@code >-}, {@code >+}) block
 * scalars collect every following indented or blank line regardless of colons inside the text; a
 * list value collects its {@code - } items. A key repeated at top level keeps the value written
 * last. A byte order mark in front of the opening dashes is skipped rather than read as part of
 * it.</p>
 *
 * <p>A file that declares no such block, or declares it without a name, yields no name — the
 * caller decides what that means (the loader leaves the Skill out of the catalog).</p>
 */
public final class SkillFrontMatter {

    /** The opening dashes: exactly three, optionally followed by spaces and trailing text. */
    private static final Pattern BEGIN = Pattern.compile("^-{3}(\\s.*)?$");

    /** The closing dashes or dots at column zero. */
    private static final Pattern END = Pattern.compile("^(-{3}|\\.{3})(\\s.*)?$");

    /** One top-level {@code key: value} line at column zero; indented keys belong to nested blocks. */
    private static final Pattern TOP_LEVEL_FIELD = Pattern.compile("^([A-Za-z0-9._-]+):\\s*(.*)$");

    /** YAML block scalar header: {@code |} or {@code >}, optional chomping/indent modifiers and comment. */
    private static final Pattern BLOCK_SCALAR =
            Pattern.compile("^([|>])(?:[+-][1-9]?|[1-9][+-]?)?(?:\\s+#.*)?\\s*$");

    /** One item of a list value under the current top-level key. */
    private static final Pattern LIST_ITEM = Pattern.compile("^ *-\\s+(.*)$");

    private static final String NAME = "name";

    private static final String DESCRIPTION = "description";

    private enum BlockStyle {
        /** {@code |}: preserves line breaks between content lines. */
        LITERAL,
        /** {@code >}: folds adjacent content lines with a single space and keeps blank lines as breaks. */
        FOLDED
    }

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

    /** Every top-level field of the block, keyed by its name; empty when the file declares no block. */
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
        BlockStyle blockStyle = null;
        StringBuilder blockBuffer = null;
        int pendingBlankLines = 0;
        boolean acceptListItems = false;

        for (int index = 1; index < lines.length; index++) {
            String line = lines[index];
            if (END.matcher(line).matches()) {
                flushBlock(values, blockBuffer);
                put(fields, key, values);
                return fields;
            }
            if (blockStyle != null) {
                if (line.isBlank()) {
                    if (blockBuffer.length() > 0) {
                        pendingBlankLines++;
                    }
                    continue;
                }
                if (isIndented(line)) {
                    appendBlockLine(blockBuffer, blockStyle, line.trim(), pendingBlankLines);
                    pendingBlankLines = 0;
                    continue;
                }
                // A non-blank column-zero line ends the block scalar and is parsed as a top-level line below.
                flushBlock(values, blockBuffer);
                blockStyle = null;
                blockBuffer = null;
                pendingBlankLines = 0;
            }
            Matcher field = TOP_LEVEL_FIELD.matcher(line);
            if (field.matches()) {
                put(fields, key, values);
                key = field.group(1);
                values = new ArrayList<>();
                String raw = field.group(2).stripTrailing();
                Matcher block = BLOCK_SCALAR.matcher(raw);
                if (block.matches()) {
                    blockStyle = "|".equals(block.group(1)) ? BlockStyle.LITERAL : BlockStyle.FOLDED;
                    blockBuffer = new StringBuilder();
                    pendingBlankLines = 0;
                    acceptListItems = false;
                } else if (!raw.isEmpty()) {
                    values.add(scalar(raw));
                    acceptListItems = false;
                } else {
                    acceptListItems = true;
                }
                continue;
            }
            if (acceptListItems) {
                Matcher item = LIST_ITEM.matcher(line);
                if (item.matches()) {
                    values.add(scalar(item.group(1).stripTrailing()));
                } else if (!line.isBlank() && isIndented(line)) {
                    // Indented non-list content belongs to a nested mapping (e.g. metadata:), not a list.
                    acceptListItems = false;
                }
            }
        }
        // A block that never closes still declared what it read, so the fields collected so far stand.
        flushBlock(values, blockBuffer);
        put(fields, key, values);
        return fields;
    }

    private static boolean isIndented(String line) {
        return !line.isEmpty() && (line.charAt(0) == ' ' || line.charAt(0) == '\t');
    }

    private static void appendBlockLine(StringBuilder buffer, BlockStyle style, String text, int pendingBlankLines) {
        if (buffer.length() == 0) {
            buffer.append(text);
            return;
        }
        if (style == BlockStyle.LITERAL) {
            buffer.append("\n".repeat(pendingBlankLines + 1)).append(text);
        } else if (pendingBlankLines > 0) {
            buffer.append("\n".repeat(pendingBlankLines)).append(text);
        } else {
            buffer.append(' ').append(text);
        }
    }

    private static void flushBlock(List<String> values, StringBuilder blockBuffer) {
        if (blockBuffer != null && blockBuffer.length() > 0) {
            values.add(blockBuffer.toString());
        }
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
