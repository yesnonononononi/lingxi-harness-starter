package com.summit.core.audit;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Objects;

/**
 * One estimate slice: its size, and its share both of the model's max range and of the context total
 * retained for this execution. The two ratios answer different questions — how full the window is,
 * and how much of what goes out this slice costs — so they are never interchangeable.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class DocumentElement<T> {
    private T tokenMeta;
    /** Share of the model max range. */
    private double ratioByMaxRange;
    /**
     * Share of {@link com.summit.core.audit.token.TokenAuditDocument#totalTokens()}.
     *
     * <p>Boxed and left {@code null} when the slice or the total is unknown: a zero share and an
     * unmeasured share are different facts, and a stored document from before this field existed
     * must not read as "0% of the context".</p>
     */
    private Double ratioByTotal;
    private String type;
    private AuditStatus status;
    private String auditDes;

    /** Size of an int slice; an absent meta (NO_DATA / FAILED) counts as nothing, never as a crash. */
    public static int tokensOf(DocumentElement<Integer> element) {
        return element == null ? 0 : Objects.requireNonNullElse(element.getTokenMeta(), 0);
    }

    /** Fills {@code ratioByTotal}, left unknown while either the slice or the total is unknown. */
    public static void applyTotalRatio(DocumentElement<Integer> element, double total) {
        if (element == null || element.getTokenMeta() == null || total <= 0) return;
        element.setRatioByTotal(element.getTokenMeta() / total);
    }
}
