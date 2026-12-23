package com.summit.runtime.conversation.section;

import com.summit.core.utils.TextUtil;
import org.jspecify.annotations.Nullable;

/**
 * Normalisation shared by the sections that print one-line list entries.
 *
 * <p>Sections keep their own line structure: the model reads headings and list items, and folding
 * a whole document onto one line throws that structure away. Only a single-line field (a
 * description inside a list entry) is collapsed, so one entry cannot break the list.
 */
final class SectionText {

    private static final int MAX_DESC_LENGTH = 300;

    private SectionText() {
    }

    /**
     * Normalizes whitespace first so leading/repeated blanks do not consume the length budget, then
     * truncates to the cap without splitting a UTF-16 surrogate pair.
     */
    static String truncateDescription(@Nullable String description) {
        String normalized = TextUtil.collapse(description);
        if (normalized.length() <= MAX_DESC_LENGTH) {
            return normalized;
        }
        int end = MAX_DESC_LENGTH;
        if (Character.isHighSurrogate(normalized.charAt(end - 1))) {
            end--;
        }
        return normalized.substring(0, end);
    }

    /** One entry's declared description, or a placeholder when it declares none. */
    static String descriptionOrPlaceholder(@Nullable String description) {
        String truncated = truncateDescription(description);
        return truncated.isEmpty() ? "no description" : truncated;
    }
}
