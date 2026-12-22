package com.summit.harness.net.sse;

import java.util.List;

/**
 * One Server-Sent Events frame: every field read up to the blank line that closes it.
 *
 * <p>The record keeps the wire values as they were parsed. {@code data} joins the {@code data:}
 * lines with {@code '\n'} and trims nothing, {@code comments} keeps the text of the {@code ':'}
 * lines so a keep-alive heartbeat stays visible to the caller, and an unusable {@code retry} value
 * is absent rather than reported as zero.</p>
 *
 * @param event    the {@code event:} value, or {@value #MESSAGE_EVENT} when the frame named none
 * @param data     the {@code data:} lines joined with {@code '\n'}; empty when the frame carried
 *                 no data line
 * @param id       the {@code id:} value carried by this frame, or {@code null} when it carried none
 * @param retry    the {@code retry:} value in milliseconds, or {@code null} when absent or malformed
 * @param comments the text after {@code ':'} of each comment line, in wire order
 */
public record SseFrame(String event, String data, String id, Long retry, List<String> comments) {

    /** Event type of a frame that named none, which is what the dispatch rules deliver. */
    public static final String MESSAGE_EVENT = "message";

    public SseFrame {
        event = event == null || event.isEmpty() ? MESSAGE_EVENT : event;
        data = data == null ? "" : data;
        comments = comments == null ? List.of() : List.copyOf(comments);
    }

    /**
     * Reports whether the frame carried comments and no payload, which is how a server keeps a
     * stream alive while it has nothing to deliver.
     *
     * @return {@code true} when the frame held at least one comment line and no data text
     */
    public boolean heartbeat() {
        return !comments.isEmpty() && data.isEmpty();
    }
}
