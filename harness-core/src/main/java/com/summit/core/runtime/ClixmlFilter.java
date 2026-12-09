package com.summit.core.runtime;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes the CLIXML envelope Windows PowerShell writes when its output is redirected.
 *
 * <p>PowerShell serialises every non-stdout record - errors, progress, verbose, {@code Write-Host}
 * information - into an XML document on stderr, prefixed with the marker line {@code #< CLIXML}.
 * Redirection forces that mode even inside {@code -EncodedCommand}, so the captured text carries a
 * whole {@code <Objs>} document instead of readable lines. The model reads that as noise, and the
 * {@code _x001B_} colour placeholders ({@link AnsiEscapeFilter} looks for the real ESC byte) and
 * {@code _x000D__x000A_} newline escapes survive as literal garbage.</p>
 *
 * <p>Merging the streams is what makes this awkward. Measured on a real redirected host, the marker
 * arrives while the command is still running and the document only at the very end, separated by
 * however much stdout the command produced in between - unbounded in both size and time. That text is
 * ordinary output and is passed on as it arrives; holding it back would stall the stream behind the
 * whole run. Only the document itself, from {@code <Objs} to {@code </Objs>}, is rewritten into what
 * it stood for: nested objects and non-error records disappear, each error record becomes its
 * message.</p>
 *
 * <p>Only the envelope is filtered: the text inside each error record is the real message and is kept,
 * with its escapes restored, because a failed command must still explain itself.</p>
 *
 * <p>Stateful for the same reason as {@link AnsiEscapeFilter}: a document spans several reads, and a
 * read can end in the middle of the marker or of the root element. The ambiguous tail of each read is
 * held back until the next one settles it.</p>
 *
 * <p>Not thread safe: one instance belongs to one output stream, read by a single thread.
 */
public final class ClixmlFilter {

    /** Marks the start of a serialised document; PowerShell writes it on its own line. */
    private static final String MARKER = "#< CLIXML";

    /** Starts the document itself, which may arrive long after the marker. */
    private static final String ROOT = "<Objs";

    /** Ends the envelope; after this the stream is ordinary text again. */
    private static final String END = "</Objs>";

    /** Nested objects: progress and {@code Write-Host} records, none of which carry useful text. */
    private static final Pattern OBJECT_RECORD = Pattern.compile("<Obj\\b.*?</Obj>", Pattern.DOTALL);

    /** One error record; its body is the message the caller needs to see. */
    private static final Pattern ERROR_RECORD = Pattern.compile("<S S=\"Error\">(.*?)</S>", Pattern.DOTALL);

    /** Records that are not errors carry no text worth keeping. */
    private static final Pattern OTHER_RECORD = Pattern.compile("<S S=\"[A-Za-z]+\">.*?</S>", Pattern.DOTALL);

    /** The root element in both its forms. */
    private static final Pattern ROOT_TAG = Pattern.compile("</?Objs\\b[^>]*>");

    /** PowerShell escapes every character it cannot place verbatim as {@code _xXXXX_}. */
    private static final Pattern ESCAPED_CODE_UNIT = Pattern.compile("_x([0-9A-Fa-f]{4})_");

    /** Where the stream currently is. */
    private enum State {
        /** Ordinary output. */
        TEXT,
        /** The marker arrived; the document it announced has not started yet. */
        ANNOUNCED,
        /** Inside the document, absorbing up to its closing tag. */
        DOCUMENT
    }

    private State state = State.TEXT;

    /** The part of a document that has arrived so far. */
    private final StringBuilder absorbing = new StringBuilder();

    /** A tail that may still turn into the marker or the root, held until the next read decides. */
    private final StringBuilder carry = new StringBuilder();

    /** Whether the line break that follows the marker has been dropped already. */
    private boolean markerLineDropped;

    /**
     * Filters one read from the output stream.
     *
     * @param chunk one read from the output stream, possibly ending mid-document
     * @return the readable text of this chunk, empty when it held nothing but the start of a document
     */
    public String filter(CharSequence chunk) {
        String pending = carry.toString() + chunk;
        carry.setLength(0);
        StringBuilder out = new StringBuilder(pending.length());
        consume(pending, out);
        return out.toString();
    }

    /**
     * Flushes what the stream still owed when it ended.
     *
     * <p>A truncated document is dropped rather than shown: what arrived of it has no readable form.
     * A held-back tail that never became the marker or the root is ordinary text and is returned.</p>
     *
     * @return the text that never became part of a document, empty when nothing was held back
     */
    public String drain() {
        String owed = carry.toString();
        carry.setLength(0);
        return owed;
    }

    /** Consumes one segment of output, moving through the states the document puts the stream in. */
    private void consume(String pending, StringBuilder out) {
        if (state == State.DOCUMENT) {
            // The closing tag can straddle a read boundary, so it is searched in what has accumulated.
            absorbing.append(pending);
            int end = absorbing.indexOf(END);
            if (end < 0) {
                return;
            }
            String envelope = absorbing.substring(0, end + END.length());
            String rest = absorbing.substring(end + END.length());
            absorbing.setLength(0);
            state = State.TEXT;
            out.append(unwrap(envelope));
            if (!rest.isEmpty()) {
                consume(rest, out);
            }
            return;
        }
        if (state == State.ANNOUNCED) {
            int at = 0;
            if (!markerLineDropped) {
                int skip = lineBreakEnd(pending);
                if (skip < 0) {
                    // The read stopped between the two halves of CRLF; the next one decides.
                    carry.append(pending);
                    return;
                }
                markerLineDropped = true;
                at = skip;
            }
            int root = pending.indexOf(ROOT, at);
            if (root < 0) {
                // Whatever follows the marker answers the model's question already, so it goes out
                // now instead of waiting for a document that may only arrive at the end of the run.
                int keep = incompleteTail(pending, at, ROOT);
                out.append(pending, at, keep);
                carry.append(pending, keep, pending.length());
                return;
            }
            out.append(pending, at, root);
            state = State.DOCUMENT;
            absorbing.append(ROOT);
            String rest = pending.substring(root + ROOT.length());
            if (!rest.isEmpty()) {
                consume(rest, out);
            }
            return;
        }
        int marker = pending.indexOf(MARKER);
        if (marker < 0) {
            int keep = incompleteTail(pending, 0, MARKER);
            out.append(pending, 0, keep);
            carry.append(pending, keep, pending.length());
            return;
        }
        out.append(pending, 0, marker);
        state = State.ANNOUNCED;
        markerLineDropped = false;
        String rest = pending.substring(marker + MARKER.length());
        if (!rest.isEmpty()) {
            consume(rest, out);
        }
    }

    /**
     * Where the line break that follows the marker ends.
     *
     * @param pending the text starting right after the marker
     * @return the offset after the break, {@code 0} when none starts here, {@code -1} when the read
     *         stops between the two halves of CRLF
     */
    private int lineBreakEnd(String pending) {
        if (pending.startsWith("\r\n")) {
            return 2;
        }
        if (pending.startsWith("\n")) {
            return 1;
        }
        return pending.endsWith("\r") ? -1 : 0;
    }

    /**
     * Where the readable part of a segment stops, the rest being a tail that may still grow into
     * {@code token}.
     *
     * @param pending the segment being filtered
     * @param from the offset the readable part starts at
     * @param token the multi-character text whose beginning may still be arriving
     * @return the offset the readable part ends at
     */
    private int incompleteTail(String pending, int from, String token) {
        int longest = Math.min(pending.length() - from, token.length() - 1);
        for (int length = longest; length > 0; length--) {
            if (pending.regionMatches(pending.length() - length, token, 0, length)) {
                return pending.length() - length;
            }
        }
        return pending.length();
    }

    /** Rewrites one {@code <Objs>} document into the text it stood for. */
    private String unwrap(String envelope) {
        String text = OBJECT_RECORD.matcher(envelope).replaceAll("");
        Matcher error = ERROR_RECORD.matcher(text);
        StringBuilder unwrapped = new StringBuilder(text.length());
        while (error.find()) {
            error.appendReplacement(unwrapped, Matcher.quoteReplacement(unescape(error.group(1))));
        }
        error.appendTail(unwrapped);
        text = OTHER_RECORD.matcher(unwrapped.toString()).replaceAll("");
        return ROOT_TAG.matcher(text).replaceAll("");
    }

    /** Restores the characters PowerShell replaced with {@code _xXXXX_} placeholders. */
    private String unescape(String value) {
        Matcher placeholder = ESCAPED_CODE_UNIT.matcher(value);
        StringBuilder text = new StringBuilder(value.length());
        while (placeholder.find()) {
            placeholder.appendReplacement(text,
                    Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(placeholder.group(1), 16))));
        }
        placeholder.appendTail(text);
        return text.toString();
    }
}
