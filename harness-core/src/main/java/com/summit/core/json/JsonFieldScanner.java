package com.summit.core.json;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the string fields of a JSON-ish text without parsing it, used when the text cannot be read as
 * JSON at all (truncated model output, prose around the fields, unbalanced braces).
 *
 * <p><b>Why not a regular expression.</b> The natural pattern for a JSON string body,
 * {@code ((?:[^"\\]|\\.)*)}, is a quantified alternation: the JDK engine recurses once per repetition
 * instead of looping, so one long value (a few thousand characters) exhausts the thread stack and the
 * caller sees a {@link StackOverflowError} where it expected a field. These methods walk the text with
 * plain indices — no recursion, no backtracking, one pass per lookup — so their cost is proportional to
 * the input and independent of the value length.
 *
 * <p>Semantics match the regexes they replace: a missing or unterminated field reads as {@code null},
 * and a truncated array keeps the items that were complete.
 */
public final class JsonFieldScanner {

    private JsonFieldScanner() {
    }

    /**
     * Reads the first {@code "name": "value"} occurrence.
     *
     * @return the unescaped value, or {@code null} when the field is absent or its string never closes
     */
    public static String readString(String text, String name) {
        int start = valueStart(text, name, '"');
        if (start < 0) {
            return null;
        }
        int end = stringEnd(text, start);
        return end < 0 ? null : unescape(text, start, end);
    }

    /**
     * Reads the string items of the first {@code "name": [...]} occurrence.
     *
     * <p>An unterminated tail (the output was cut mid-item) yields the items that were already closed;
     * an unterminated array itself is fine — only the missing {@code ]} is tolerated.
     *
     * @return the unescaped items, or {@code null} when the field or its {@code [} is absent
     */
    public static List<String> readStringArray(String text, String name) {
        int start = valueStart(text, name, '[');
        if (start < 0) {
            return null;
        }
        List<String> items = new ArrayList<>();
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ']') {
                return items;
            }
            if (c != '"') {
                i++;
                continue;
            }
            int end = stringEnd(text, i + 1);
            if (end < 0) {
                // Cut mid-item: keep what was complete, drop the fragment.
                return items;
            }
            items.add(unescape(text, i + 1, end));
            i = end + 1;
        }
        return items;
    }

    /** Index right after the opening bracket/quote that follows {@code "name":}, or -1. */
    private static int valueStart(String text, String name, char opener) {
        if (text == null || name == null) {
            return -1;
        }
        String key = '"' + name + '"';
        int at = text.indexOf(key);
        while (at >= 0) {
            int i = skipWhitespace(text, at + key.length());
            if (i < text.length() && text.charAt(i) == ':') {
                i = skipWhitespace(text, i + 1);
                if (i < text.length() && text.charAt(i) == opener) {
                    return i + 1;
                }
            }
            // Same key further on: models repeat keys (completed plus completed[]), keep looking.
            at = text.indexOf(key, at + 1);
        }
        return -1;
    }

    private static int skipWhitespace(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /** Index of the quote closing the string that starts at {@code from}, or -1 at end of text. */
    private static int stringEnd(String text, int from) {
        int i = from;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '"') {
                return i;
            }
            i++;
        }
        return -1;
    }

    /** Resolves the escapes a model writes inside a JSON string value. */
    private static String unescape(String text, int from, int to) {
        int slash = text.indexOf('\\', from);
        if (slash < 0 || slash >= to) {
            return text.substring(from, to);
        }
        StringBuilder out = new StringBuilder(to - from);
        out.append(text, from, slash);
        int i = slash;
        while (i < to) {
            char c = text.charAt(i);
            if (c != '\\' || i + 1 >= to) {
                out.append(c);
                i++;
                continue;
            }
            char next = text.charAt(i + 1);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                default -> out.append(next);
            }
            i += 2;
        }
        return out.toString();
    }
}
