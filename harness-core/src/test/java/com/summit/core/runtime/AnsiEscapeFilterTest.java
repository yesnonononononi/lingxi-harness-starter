package com.summit.core.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Escape sequences must never reach the snapshot, the model result or the streaming listener. */
class AnsiEscapeFilterTest {

    @Test
    void removesColourSequencesAndKeepsTheText() {
        // Exactly what picocolors emits for dim+magenta on win32, where colour is forced even into a pipe.
        assertEquals("dimmag", new AnsiEscapeFilter().filter("\u001b[2mdim\u001b[22m\u001b[35mmag\u001b[39m"));
    }

    @Test
    void finishesASequenceThatIsSplitAcrossReads() {
        AnsiEscapeFilter filter = new AnsiEscapeFilter();
        assertEquals("", filter.filter("\u001b[3"));
        assertEquals("red", filter.filter("2mred\u001b[39"));
        assertEquals("", filter.filter("m"));
        assertEquals("tail", filter.filter("tail"));
    }

    @Test
    void removesWindowTitleSequencesInBothTerminatorForms() {
        AnsiEscapeFilter filter = new AnsiEscapeFilter();
        assertEquals("done", filter.filter("\u001b]0;vite\u0007done"));
        assertEquals("done", filter.filter("\u001b]0;vite\u001b\\done"));
    }

    @Test
    void keepsLayoutControlCharactersAndPlainText() {
        assertEquals("a\r\nb\tc", new AnsiEscapeFilter().filter("a\r\nb\tc"));
    }

    @Test
    void removesCharacterSetDesignators() {
        AnsiEscapeFilter filter = new AnsiEscapeFilter();
        // The introducer range is 0x20-0x2F; both ends swallow the character that selects the set.
        assertEquals("plain", filter.filter("\u001b(Bplain"));
        assertEquals("lain", filter.filter("\u001b plain"));
        assertEquals("lain", filter.filter("\u001b/plain"));
    }

    @Test
    void tracksTheSequenceGrammarAtItsBoundaries() {
        AnsiEscapeFilter filter = new AnsiEscapeFilter();
        // Final byte range is 0x40-0x7E: both ends end the sequence, neither character is text.
        assertEquals("A", filter.filter("\u001b[@A"));
        assertEquals("tail", filter.filter("\u001b[1~tail"));
        // Parameter bytes reach 0x3F and intermediate bytes start at 0x20, as in ESC[?25h and ESC[2 q.
        assertEquals("ok", filter.filter("\u001b[?25hok"));
        assertEquals("ok", filter.filter("\u001b[2 qok"));
    }

    @Test
    void restartsWhenAnEscapeInterruptsASequence() {
        assertEquals("ok", new AnsiEscapeFilter().filter("\u001b[1\u001b[2mok"));
    }

    @Test
    void resumesAnOscThatOnlyNestsAnEscape() {
        assertEquals("ok", new AnsiEscapeFilter().filter("\u001b]0;a\u001bb\u0007ok"));
    }

    @Test
    void dropsASequenceThatTheStreamNeverCompletes() {
        AnsiEscapeFilter filter = new AnsiEscapeFilter();
        assertEquals("tail", filter.filter("tail\u001b[12"));
        assertEquals("", filter.filter(""));
    }
}
