package com.summit.runtime.conversation.section;

import com.summit.core.compact.Tokenizer;
import com.summit.core.utils.TextUtil;
import org.jspecify.annotations.Nullable;

/**
 * Normalisation shared by the sections that print one-line list entries.
 *
 * <p>Sections keep their own line structure: the model reads headings and list items, and folding
 * a whole document onto one line throws that structure away. Only a single-line field (a
 * description inside a list entry) is collapsed, so one entry cannot break the list.</p>
 */
final class SectionText {

    private static final int MAX_DESC_LENGTH = 300;

    private SectionText() {
    }

    /** One entry's declared description, or a placeholder when it declares none. */
    static String descriptionOrPlaceholder(@Nullable String description) {
        String truncated = truncateDescription(description);
        return truncated.isEmpty() ? "no description" : truncated;
    }

    /** The collapsed description of one entry, within {@link #MAX_DESC_LENGTH} characters. */
    static String truncateDescription(@Nullable String description) {
        return truncateChars(description, MAX_DESC_LENGTH);
    }

    /**
     * Collapses {@code text} onto one line and cuts it to at most {@code maxChars} characters
     * without splitting a surrogate pair.
     *
     * @param text     the text to normalise; {@code null} means there is none
     * @param maxChars the character ceiling; a non-positive ceiling yields an empty string
     */
    static String truncateChars(@Nullable String text, int maxChars) {
        String normalized = TextUtil.collapse(text);
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        int end = Math.max(0, maxChars);
        if (end > 0 && Character.isHighSurrogate(normalized.charAt(end - 1))) {
            end--;
        }
        return normalized.substring(0, end);
    }

    /**
     * The longest prefix of {@code text} that stays within {@code maxTokens}.
     *
     * <p>Deliberately markerless: a list entry cut inside its own line reads as a shorter
     * description, while an {@code [OUTPUT_TRUNCATED]} marker would spend the very budget it
     * reports on and read as a clipped document.
     *
     * @param text      the text to cut; never {@code null}
     * @param maxTokens token ceiling of the result; a non-positive ceiling yields an empty string
     * @param tokenizer counter the ceiling is measured with
     */
    static String truncateToTokens(String text, int maxTokens, Tokenizer tokenizer) {
        if (text.isEmpty() || maxTokens <= 0) {
            return "";
        }
        if (tokenizer.countText(text) <= maxTokens) {
            return text;
        }
        int low = 0;
        int high = text.length();
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (tokenizer.countText(text.substring(0, mid)) <= maxTokens) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        if (low > 0 && Character.isHighSurrogate(text.charAt(low - 1))) {
            low--;
        }
        return text.substring(0, low);
    }
}
