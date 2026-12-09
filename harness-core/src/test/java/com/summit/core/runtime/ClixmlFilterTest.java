package com.summit.core.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A redirected Windows PowerShell host writes CLIXML on stderr; the readable part is the error text
 * inside it, not the envelope.
 *
 * <p>The reads below follow the shape measured on a real host: the marker arrives while the command
 * is still running, the command's own output follows it, and the document only comes at the end.</p>
 */
class ClixmlFilterTest {

    /** Captured verbatim from Windows PowerShell 5.1 with stderr redirected. */
    private static final String PS51_ERROR =
            "#< CLIXML\r\n<Objs Version=\"1.1.0.1\" xmlns=\"http://schemas.microsoft.com/powershell/2004/04\">"
                    + "<S S=\"Error\">Write-Error \"damn\" : damn_x000D__x000A_</S>"
                    + "<S S=\"Error\">    + CategoryInfo          : NotSpecified: (:) [Write-Error]</S>"
                    + "</Objs>";

    @Test
    void keepsTheErrorTextAndDropsTheEnvelope() {
        assertEquals("Write-Error \"damn\" : damn\r\n    + CategoryInfo          : NotSpecified: (:) [Write-Error]",
                new ClixmlFilter().filter(PS51_ERROR));
    }

    @Test
    void restoresTheEscapedNewlinePlaceholders() {
        // _x000D__x000A_ is CRLF; leaving it literal is what made the old output unreadable.
        assertEquals("a\r\nb",
                new ClixmlFilter().filter("#< CLIXML\r\n<Objs><S S=\"Error\">a_x000D__x000A_b</S></Objs>"));
    }

    @Test
    void restoresEscapedColourPlaceholdersThatTheAnsiFilterCannotSee() {
        // pwsh 7 wraps error text in literal _x001B_[31;1m, not in a real ESC byte.
        assertEquals("\u001b[31;1mdamn\u001b[0m",
                new ClixmlFilter().filter("#< CLIXML\r\n<Objs><S S=\"Error\">_x001B_[31;1mdamn_x001B_[0m</S></Objs>"));
    }

    @Test
    void removesProgressAndInformationRecordsAlongWithTheEnvelope() {
        assertEquals("", new ClixmlFilter().filter(
                "#< CLIXML\r\n<Objs Version=\"1.1.0.1\"><Obj S=\"progress\" RefId=\"0\">"
                        + "<MS><I64 N=\"SourceId\">1</I64><AV>Preparing modules for first use.</AV></MS>"
                        + "</Obj></Objs>"));
    }

    @Test
    void passesTheCommandOutputThatArrivesBetweenTheMarkerAndTheDocument() {
        ClixmlFilter filter = new ClixmlFilter();
        // Measured: the marker came at 675 ms and the document at 3110 ms, with three stdout lines
        // between them. Holding those lines would stall the stream behind the whole run.
        assertEquals("", filter.filter("#< CLIXML\r\n"));
        assertEquals("first\r\n", filter.filter("first\r\n"));
        assertEquals("second\r\n", filter.filter("second\r\n"));
        assertEquals("third\r\n", filter.filter("third\r\n"));
        assertEquals("kaboom\r\n", filter.filter(
                "<Objs Version=\"1.1.0.1\"><S S=\"Error\">kaboom_x000D__x000A_</S></Objs>"));
    }

    @Test
    void doesNotHoldBackTheCommandOutputWhileWaitingForADocument() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\n"));
        // No waiting for an end that may never come: the text is owed on the read that produced it.
        assertEquals("still running\n", filter.filter("still running\n"));
    }

    @Test
    void finishesADocumentSplitAcrossReads() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\r\n<Objs><S S=\"Error\">bo"));
        assertEquals("boom", filter.filter("om</S></Objs>"));
    }

    @Test
    void finishesADocumentSplitInsideItsClosingTag() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\r\n<Objs><S S=\"Error\">boom</S></Ob"));
        // The tag only completes on the second read, which is what releases the error text.
        assertEquals("boom", filter.filter("js>"));
    }

    @Test
    void finishesADocumentSplitInsideItsRootElement() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\r\n<Ob"));
        assertEquals("boom", filter.filter("js><S S=\"Error\">boom</S></Objs>"));
    }

    @Test
    void dropsATruncatedDocumentInsteadOfLeakingHalfOfIt() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\r\n<Objs><S S=\"Error\">cut off"));
        // The half that arrived has no readable form, so nothing is owed at the end either.
        assertEquals("", filter.drain());
    }

    @Test
    void passesOrdinaryTextThroughUntouched() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("plain output\n", filter.filter("plain output\n"));
        assertEquals("", filter.filter(""));
    }

    @Test
    void keepsTextThatFollowsTheDocumentOnTheSameRead() {
        assertEquals("boom\r\nafter\n", new ClixmlFilter().filter(
                "#< CLIXML\r\n<Objs><S S=\"Error\">boom_x000D__x000A_</S></Objs>after\n"));
    }

    @Test
    void holdsBackAMarkerSplitAcrossReads() {
        ClixmlFilter filter = new ClixmlFilter();
        // "#< CL" could still be the marker, so it waits for the next read instead of being shown.
        assertEquals("text", filter.filter("text#< CL"));
        // The marker completes on the next read, and with it the document it announced.
        assertEquals("boom", filter.filter("IXML\r\n<Objs><S S=\"Error\">boom</S></Objs>"));
    }

    @Test
    void holdsBackAReadThatStopsInsideTheLineBreakAfterTheMarker() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIXML\r"));
        assertEquals("boom", filter.filter("\n<Objs><S S=\"Error\">boom</S></Objs>"));
    }

    @Test
    void drainReturnsAHeldBackTailThatNeverBecameAMarker() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("", filter.filter("#< CLIX"));
        assertEquals("#< CLIX", filter.drain());
        // Owed only once, or the caller would see the tail repeated at the end of every stream.
        assertEquals("", filter.drain());
    }

    @Test
    void aMarkerThatNoDocumentFollowsCostsNothing() {
        ClixmlFilter filter = new ClixmlFilter();
        // Output that merely prints the marker is ordinary text; the rest of the stream still flows.
        assertEquals("", filter.filter("#< CLIXML\r\n"));
        assertEquals("not a document\n", filter.filter("not a document\n"));
        assertEquals("more\n", filter.filter("more\n"));
    }

    @Test
    void startsFreshAfterAFinishedDocument() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("boom", filter.filter("#< CLIXML\r\n<Objs><S S=\"Error\">boom</S></Objs>"));
        assertEquals("plain\n", filter.filter("plain\n"));
    }

    @Test
    void startsFreshAfterAMarkerSplitAcrossReads() {
        ClixmlFilter filter = new ClixmlFilter();
        assertEquals("text", filter.filter("text#< CL"));
        assertEquals("boom", filter.filter("IXML\r\n<Objs><S S=\"Error\">boom</S></Objs>"));
        // The held-back tail is spent; carrying it again would prefix later output with it.
        assertEquals("more\n", filter.filter("more\n"));
    }

    @Test
    void acceptsTextRightAfterTheMarkerWithoutALineBreak() {
        ClixmlFilter filter = new ClixmlFilter();
        // No line break to drop: the text after the marker is owed right away.
        assertEquals("abc", filter.filter("#< CLIXMLabc"));
        assertEquals("boom", filter.filter("<Objs><S S=\"Error\">boom</S></Objs>"));
    }

    @Test
    void findsASecondDocumentInTheSameStream() {
        assertEquals("one two", new ClixmlFilter().filter(
                "#< CLIXML\r\n<Objs><S S=\"Error\">one</S></Objs> "
                        + "#< CLIXML\r\n<Objs><S S=\"Error\">two</S></Objs>"));
    }
}
