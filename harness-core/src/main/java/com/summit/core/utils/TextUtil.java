package com.summit.core.utils;

import java.util.Locale;

/**
 * Text normalization shared by the layers that compare or publish names.
 */
public final class TextUtil {

    private TextUtil() {
    }

    /**
     * Collapses every run of whitespace into one blank and trims both ends, so a multi-line
     * description cannot break a single-line entry.
     *
     * @param text the text to collapse; may be {@code null}
     * @return the collapsed text, or an empty string when there was none
     */
    public static String collapse(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    /**
     * Normalizes a value that names a keyword: trimmed and lowercased.
     *
     * @param value the value to normalize; may be {@code null} or blank
     * @return the normalized value, or {@code null} when nothing was stated
     */
    public static String lowercaseOrNull(String value) {
        return value == null || value.isBlank() ? null : value.strip().toLowerCase(Locale.ROOT);
    }
}
