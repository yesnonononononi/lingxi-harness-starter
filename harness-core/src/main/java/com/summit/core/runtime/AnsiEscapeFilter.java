package com.summit.core.runtime;

/**
 * Removes ANSI escape sequences from a command's captured output.
 *
 * <p>Child processes colourise far more often than a pipe should allow. Any process has to honour
 * {@code FORCE_COLOR}, {@code --color} or {@code CI}, and a large part of the Node tooling
 * (picocolors and everything built on it, such as the vite or rollup reporters) enables colour
 * whenever {@code platform === "win32"} - the TTY check never happens there. The captured text is
 * read as plain text by the model, persisted in task records and rendered in a {@code <pre>} block,
 * so a sequence is never interpreted: it only appears as garbage such as {@code [2m[32m} and it
 * burns output budget that the caller meant to spend on content.
 *
 * <p>Stripping therefore happens here, unconditionally, instead of per platform or per command: the
 * platform-gated variant would resurface the moment a pipeline sets {@code CI}.
 *
 * <p>The filter is stateful on purpose. A sequence can be split across two reads
 * ({@code "\u001b[3"} then {@code "2m"}), so an incomplete tail is held back and finished by the
 * next chunk instead of leaking the part that was already consumed.
 *
 * <p>Control characters that are not escape sequences - carriage returns, backspaces, form feeds -
 * are kept as they are: they carry layout meaning that only the consumer may decide about.
 *
 * <p>Not thread safe: one instance belongs to one output stream, read by a single thread.
 */
public final class AnsiEscapeFilter {

    /** Introducer of every escape sequence ({@code ESC}, {@code 0x1B}). */
    private static final char ESC = 0x1B;

    /** Terminates an OSC sequence when the producer does not use the two-character form. */
    private static final char BEL = 0x07;

    /** Where the next character is expected to fall. */
    private enum State { TEXT, ESCAPE, DESIGNATOR, CSI, OSC, OSC_ESCAPE }

    private State state = State.TEXT;

    /**
     * Appends every character of {@code chunk} that is not part of an escape sequence.
     *
     * <p>A trailing incomplete sequence produces no output for now; the remaining characters arrive
     * through the next call. Calling this again after the stream ended simply returns an empty
     * string, because a truncated sequence has nothing worth keeping.
     *
     * @param chunk one read from the output stream, possibly ending mid-sequence
     * @return the printable text of this chunk, empty when it held nothing but sequences
     */
    public String filter(CharSequence chunk) {
        int length = chunk.length();
        StringBuilder kept = new StringBuilder(length);
        int cursor = 0;
        while (cursor < length) {
            char current = chunk.charAt(cursor);
            switch (state) {
                case TEXT -> {
                    if (current == ESC) state = State.ESCAPE;
                    else kept.append(current);
                    cursor++;
                }
                // ESC alone says nothing yet: one printable byte may end the escape (ESC 7) or open a
                // longer form (CSI, OSC), and the 0x20-0x2F range introduces a character-set designator
                // such as ESC ( B.
                case ESCAPE -> {
                    state = switch (current) {
                        case '[' -> State.CSI;
                        case ']' -> State.OSC;
                        default -> current >= 0x20 && current <= 0x2F ? State.DESIGNATOR : State.TEXT;
                    };
                    cursor++;
                }
                case DESIGNATOR -> { state = State.TEXT; cursor++; }
                // Parameter bytes 0x30-0x3F and intermediate bytes 0x20-0x2F belong to the sequence and
                // end at the first final byte 0x40-0x7E. Anything else means the producer broke off, so
                // the sequence is abandoned without consuming the offending character - an ESC landing
                // here simply restarts through the TEXT branch above.
                case CSI -> {
                    if (current >= 0x40 && current <= 0x7E) { state = State.TEXT; cursor++; }
                    else if (current >= 0x20 && current <= 0x3F) cursor++;
                    else state = State.TEXT;
                }
                case OSC -> {
                    if (current == BEL) { state = State.TEXT; cursor++; }
                    else if (current == ESC) { state = State.OSC_ESCAPE; cursor++; }
                    else cursor++;
                }
                // ESC inside an OSC opens the two-character string terminator; anything else resumes it.
                case OSC_ESCAPE -> {
                    state = current == '\\' ? State.TEXT : State.OSC;
                    cursor++;
                }
            }
        }
        return kept.toString();
    }
}
