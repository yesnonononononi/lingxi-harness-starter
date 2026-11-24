package com.summit.core.audit.token;

import com.summit.core.audit.DocumentElement;
import com.summit.core.audit.token.tool.ToolAuditDocument;

/**
 * Estimates for the retained context. Tool arguments contribute to toolTokens, and non-text user
 * attachments are reported separately in otherTokens.
 *
 * <p>Every slice carries two shares: of the model max range (how full the window is) and of
 * {@link #totalTokens()} (where the context budget actually went).</p>
 */
public record TokenAuditDocument(
        DocumentElement<Integer> assistantTokens,
        DocumentElement<Integer> userTokens,
        DocumentElement<ToolAuditDocument> toolTokens,
        DocumentElement<Integer> systemTokens,
        OtherTokens otherTokens
) {

    /**
     * Whole retained context. Absent slices (no history, failed estimate, missing tool call) count
     * as nothing: a report that cannot measure one bucket must still describe the others.
     */
    public int totalTokens() {
        return DocumentElement.tokensOf(assistantTokens)
                + DocumentElement.tokensOf(userTokens)
                + DocumentElement.tokensOf(systemTokens)
                + toolTokenCount()
                + (otherTokens == null ? 0 : otherTokens.effectiveTokens());
    }

    /** Shares of {@link #totalTokens()}; a zero total leaves them at zero instead of dividing by it. */
    public void calcRatioByTotal() {
        double total = totalTokens();
        if (total <= 0) return;
        DocumentElement.applyTotalRatio(assistantTokens, total);
        DocumentElement.applyTotalRatio(userTokens, total);
        DocumentElement.applyTotalRatio(systemTokens, total);
        if (toolTokens != null && toolTokens.getTokenMeta() != null) {
            toolTokens.setRatioByTotal(toolTokenCount() / total);
        }
        if (otherTokens != null) otherTokens.calcRatioByTotal(total);
    }

    private int toolTokenCount() {
        return toolTokens == null || toolTokens.getTokenMeta() == null ? 0 : toolTokens.getTokenMeta().toolTokens();
    }
}
