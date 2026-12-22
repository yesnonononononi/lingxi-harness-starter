package com.summit.harness.net.sse;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads Server-Sent Events frames from a character stream.
 *
 * <p>A frame is everything up to the blank line that closes it, and the incomplete frame still in
 * flight when the stream ends is delivered before the reader reports exhaustion. The reader holds
 * no policy of its own: it does not interpret {@code data} payloads, does not reconnect, and
 * imposes no timeout.</p>
 *
 * <p>Line terminators are the ones {@link BufferedReader} accepts, so {@code '\n'}, {@code '\r'}
 * and {@code "\r\n"} all close a line. One thread at a time may call {@link #next()}. {@link
 * #close()} may be called from another thread to interrupt a blocked read: it closes the
 * underlying stream, which makes the blocked {@code next()} fail with an {@link IOException}
 * instead of waiting for a peer that may never answer.</p>
 */
public final class SseEventReader implements Closeable {

    private final BufferedReader source;
    private String lastEventId;
    private boolean exhausted;

    /**
     * Creates a reader over the given character stream.
     *
     * @param source the stream to read frames from, closed by {@link #close()}
     * @throws NullPointerException when {@code source} is {@code null}
     */
    public SseEventReader(Reader source) {
        Objects.requireNonNull(source, "source");
        this.source = source instanceof BufferedReader buffered ? buffered : new BufferedReader(source);
    }

    /**
     * Returns the next frame.
     *
     * @return the next frame, or an empty result once the stream ended and its last frame was
     *         delivered
     * @throws IOException when the stream cannot be read, including when {@link #close()}
     *         interrupted the read
     */
    public Optional<SseFrame> next() throws IOException {
        if (exhausted) {
            return Optional.empty();
        }
        Accumulator frame = new Accumulator();
        String line;
        while ((line = source.readLine()) != null) {
            if (line.isEmpty()) {
                // A blank line closes the frame; one that separates nothing is dropped.
                if (frame.isPending()) {
                    return Optional.of(deliver(frame));
                }
                continue;
            }
            if (line.charAt(0) == ':') {
                frame.addComment(line.substring(1));
                continue;
            }
            frame.addField(line);
        }
        exhausted = true;
        return frame.isPending() ? Optional.of(deliver(frame)) : Optional.empty();
    }

    /**
     * Returns the last event id seen so far.
     *
     * <p>While {@link SseFrame#id()} reports only the id a single frame carried, this value
     * carries the most recent id across frames - an empty {@code id:} resets it to the empty string
     * - so a reconnecting client can send it back as {@code Last-Event-ID}.</p>
     *
     * @return the last event id, or {@code null} when no frame has carried one yet
     */
    public String lastEventId() {
        return lastEventId;
    }

    /**
     * Closes the underlying stream, which also unblocks a {@link #next()} waiting on another
     * thread.
     *
     * @throws IOException when the stream fails to close
     */
    @Override
    public void close() throws IOException {
        source.close();
    }

    /** Promotes a finished frame to the caller and keeps its id as the running last event id. */
    private SseFrame deliver(Accumulator frame) {
        SseFrame delivered = frame.build();
        if (delivered.id() != null) {
            lastEventId = delivered.id();
        }
        return delivered;
    }

    /** One frame under construction: the field lines read since the previous blank line. */
    private static final class Accumulator {

        private final StringBuilder data = new StringBuilder();
        private final List<String> comments = new ArrayList<>();
        private String event;
        private String id;
        private Long retry;
        private boolean dataSeen;
        private boolean pending;

        void addComment(String comment) {
            comments.add(comment);
            pending = true;
        }

        void addField(String line) {
            int colon = line.indexOf(':');
            String name = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : stripOneLeadingSpace(line.substring(colon + 1));
            switch (name) {
                case "data" -> addData(value);
                case "event" -> {
                    event = value;
                    pending = true;
                }
                case "id" -> {
                    // An id containing NUL is unusable, so the field is dropped as the rules ask.
                    if (value.indexOf('\u0000') < 0) {
                        id = value;
                        pending = true;
                    }
                }
                case "retry" -> {
                    Long millis = parseRetry(value);
                    if (millis != null) {
                        retry = millis;
                        pending = true;
                    }
                }
                default -> {
                    // An unknown field carries no meaning for this reader.
                }
            }
        }

        boolean isPending() {
            return pending;
        }

        SseFrame build() {
            return new SseFrame(event, data.toString(), id, retry, comments);
        }

        private void addData(String value) {
            if (dataSeen) {
                data.append('\n');
            }
            data.append(value);
            dataSeen = true;
            pending = true;
        }

        /** Removes at most one leading space; every other character of the value is preserved. */
        private static String stripOneLeadingSpace(String value) {
            return value.startsWith(" ") ? value.substring(1) : value;
        }

        /** A retry value is a plain digit string; anything else leaves the reconnection time unset. */
        private static Long parseRetry(String value) {
            if (value.isEmpty()) {
                return null;
            }
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                if (character < '0' || character > '9') {
                    return null;
                }
            }
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException overflow) {
                // A digit string wider than a long cannot express a reconnection time.
                return null;
            }
        }
    }
}
