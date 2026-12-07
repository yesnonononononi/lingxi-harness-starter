package com.summit.core.conversation.message.content;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.summit.core.conversation.message.ContentType;
import com.summit.core.exception.NonRetriableModelException;
import lombok.Getter;

/**
 * A PDF document carried inline as base64 data.
 *
 * <p>Both supported protocols accept a PDF natively, so the payload travels as a document instead
 * of being flattened into text: the model then sees the layout, tables and figures that local text
 * extraction would drop.</p>
 *
 * <p>The inline budget is not owned here. A caller decides what one request may carry — the limit
 * lives on the request configuration — and {@link #ensureWithin(long)} only applies it.</p>
 */
@Getter
public class PdfFileContent implements Content {

    /** Media type both supported protocols require for an inline PDF document. */
    public static final String MEDIA_TYPE = "application/pdf";

    /** Name used when a document arrives without one; some protocols require the field. */
    private static final String FALLBACK_FILE_NAME = "attachment.pdf";

    private final String base64Data;
    private final String fileName;

    @JsonCreator
    public PdfFileContent(@JsonProperty("base64Data") String base64Data,
                          @JsonProperty("fileName") String fileName) {
        this.base64Data = base64Data;
        this.fileName = fileName;
    }

    public static PdfFileContent from(String base64Data, String fileName) {
        return new PdfFileContent(base64Data, fileName);
    }

    @Override
    public ContentType type() {
        return ContentType.PDF;
    }

    /** @return the document name announced to the provider, never blank */
    public String name() {
        return fileName == null || fileName.isBlank() ? FALLBACK_FILE_NAME : fileName;
    }

    /**
     * Decoded size of the payload.
     *
     * <p>Derived from the encoded length instead of decoding, so a budget check costs nothing and
     * never materializes a second copy of a multi-megabyte document.</p>
     *
     * @return the octet count of the decoded document, {@code 0} when no data is present
     */
    public long byteSize() {
        if (base64Data == null) {
            return 0L;
        }
        int length = base64Data.length();
        int padding = length > 0 && base64Data.charAt(length - 1) == '=' ? 1 : 0;
        if (length - padding > 0 && base64Data.charAt(length - padding - 1) == '=') {
            padding++;
        }
        return Math.max(0L, (long) length * 3 / 4 - padding);
    }

    /**
     * Rejects a document that would exceed the caller's inline budget.
     *
     * <p>The check runs before serialization. A PDF is the one attachment whose token cost grows
     * with the file itself, so an oversized document has to fail as a request error naming the
     * budget, not as an opaque provider rejection of a multi-megabyte body.</p>
     *
     * <p>Nothing is truncated and nothing degrades to text extraction: a silently shortened
     * document reads as a complete answer to whoever asked the question.</p>
     *
     * @param maxBytes octets allowed for the decoded document
     * @throws NonRetriableModelException when the payload is absent or larger than {@code maxBytes}
     */
    public void ensureWithin(long maxBytes) {
        if (base64Data == null || base64Data.isBlank()) {
            throw new NonRetriableModelException("PDF document '" + name() + "' carries no base64 data", null);
        }
        long bytes = byteSize();
        if (bytes > maxBytes) {
            throw new NonRetriableModelException("PDF document '" + name() + "' is " + bytes
                    + " bytes, above the " + maxBytes + "-byte inline limit; raise maxPdfBytes to send it", null);
        }
    }
}
