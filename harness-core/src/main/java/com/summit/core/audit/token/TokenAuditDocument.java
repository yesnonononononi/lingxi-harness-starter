package com.summit.core.audit.token;

import com.summit.core.audit.DocumentElement;
import com.summit.core.audit.token.tool.ToolAuditDocument;
import com.summit.core.audit.token.tool.ToolElement;

/**
 * Estimates for the retained context. Tool arguments contribute to toolTokens, and non-text user
 * attachments are reported separately in otherTokens.
 *
 * <p>Every slice carries two shares: of the model max range (how full the window is) and of
 * {@link #totalTokens()} (where the context budget actually went).</p>
 *
 * <p><b>{@link #totalTokens()} is the single denominator behind every {@code ratioByTotal}.</b>
 * It is the sum of this document's estimated buckets — <b>not</b> the input the model actually
 * received. The real input also carries request framing / primers that live in no bucket, which
 * callers express with the session context total instead. So a share times this denominator is the
 * slice's own token count, while a share times the live session total is meaningless; and the gap
 * between those two totals must never be papered over with this denominator.</p>
 *
 * <p>The denominator is not serialized: callers recompute it through this method, so reading an old
 * snapshot re-derives it under the <i>current</i> bucket rules. Adding or removing a bucket then
 * only changes this one place, instead of leaving a stored denominator and stored shares
 * disagreeing with each other.</p>
 */
public record TokenAuditDocument(
        DocumentElement<Integer> assistantTokens,
        DocumentElement<Integer> userTokens,
        DocumentElement<ToolAuditDocument> toolTokens,
        DocumentElement<Integer> systemTokens,
        OtherTokens otherTokens
) {

    /**
     * Whole retained context, and the one denominator every {@code ratioByTotal} divides by.
     *
     * <p>Sum of the estimated buckets. Absent slices (no history, failed estimate, missing tool
     * call) count as nothing: a report that cannot measure one bucket must still describe the
     * others, at the cost of a slightly smaller denominator — which is exactly what callers weigh
     * when they decide how much to trust the report.</p>
     *
     * <p>It is neither the model max range (window capacity, see {@code ratioByMaxRange}) nor the
     * live context total of the session (what was really sent, request framing included). The three
     * totals are not interchangeable; mixing them produces a report whose shares sum to 100% yet
     * multiply into token counts of their own.</p>
     *
     * @return non-negative denominator; an entirely empty report returns 0, which leaves every
     *         share unknown rather than zero
     */
    public int totalTokens() {
        return DocumentElement.tokensOf(assistantTokens)
                + DocumentElement.tokensOf(userTokens)
                + DocumentElement.tokensOf(systemTokens)
                + toolTokenCount()
                + (otherTokens == null ? 0 : otherTokens.effectiveTokens());
    }

    /** Shares of {@link #totalTokens()}; a zero total leaves them unknown instead of dividing by it. */
    public void calcRatioByTotal() {
        double total = totalTokens();
        if (total <= 0) return;
        DocumentElement.applyTotalRatio(assistantTokens, total);
        DocumentElement.applyTotalRatio(userTokens, total);
        DocumentElement.applyTotalRatio(systemTokens, total);
        calcToolRatios(total);
        if (otherTokens != null) otherTokens.calcRatioByTotal(total);
    }

    private void calcToolRatios(double total) {
        ToolAuditDocument tools = toolTokens == null ? null : toolTokens.getTokenMeta();
        if (tools == null) return;
        toolTokens.setRatioByTotal(tools.toolTokens() / total);
        applyToolRatio(tools.mcpDetail(), total);
        applyToolRatio(tools.skillDetail(), total);
    }

    private int toolTokenCount() {
        return toolTokens == null || toolTokens.getTokenMeta() == null ? 0 : toolTokens.getTokenMeta().toolTokens();
    }

    /** Source groups are slices of the tool bucket, so they share the same denominator. */
    private static void applyToolRatio(DocumentElement<ToolElement> element, double total) {
        if (element == null || element.getTokenMeta() == null) return;
        element.setRatioByTotal(element.getTokenMeta().totalTokens() / total);
    }
}
