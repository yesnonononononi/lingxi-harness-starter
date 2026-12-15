package com.summit.core.tool;

import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.conversation.message.Message;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ToolOutputTruncationTicketTest {

    private static final int MAX_OUTPUT = 10;

    private final CountingTokenizer tokenizer = new CountingTokenizer();
    private final ToolOutputTruncationTicket ticket =
            new ToolOutputTruncationTicket(tokenizer, MAX_OUTPUT, OutputTruncation.HEAD);

    @Test
    void repeatedConsumptionAnswersWithTheFirstFrozenResult() {
        TruncatedText first = ticket.consume("A".repeat(100));
        TruncatedText second = ticket.consume("B".repeat(100));

        // One call is one consumption: the later argument is ignored, not turned into a second result.
        assertSame(first, second);
        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(ticket.isConsumed());
        assertTrue(ticket.matchesSource("A".repeat(100)));
        assertFalse(ticket.matchesSource("B".repeat(100)));
    }

    @Test
    void finalResolutionReusesTheFrozenResultWhileTheTextIsUnchanged() {
        TruncatedText preview = ticket.consume("A".repeat(100));
        TruncatedText settled = ticket.resolveFinal("A".repeat(100));

        assertSame(preview, settled);
        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(ticket.matchesSource("A".repeat(100)));
    }

    @Test
    void finalResolutionTruncatesWhenNothingConsumedTheTicket() {
        assertFalse(ticket.isConsumed());

        TruncatedText settled = ticket.resolveFinal("A".repeat(100));

        assertEquals(1, tokenizer.truncateCalls());
        assertTrue(settled.truncated());
        assertFalse(ticket.matchesSource("A".repeat(100)));
        assertFalse(ticket.isConsumed());
    }

    @Test
    void finalResolutionTruncatesAgainWhenTheTextWasRewrittenToFitTheBudget() {
        ticket.consume("A".repeat(100));
        TruncatedText settled = ticket.resolveFinal("short");

        assertFalse(ticket.matchesSource("short"));
        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("short", settled.text());
        assertFalse(settled.truncated());
        assertTrue(ticket.matchesSource("A".repeat(100)));
    }

    @Test
    void finalResolutionTruncatesAgainWhenAnEqualLengthRewriteChangedTheContent() {
        ticket.consume("A".repeat(100));
        TruncatedText settled = ticket.resolveFinal("B".repeat(100));

        assertFalse(ticket.matchesSource("B".repeat(100)));
        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("B".repeat(MAX_OUTPUT), settled.text());
    }

    @Test
    void absentOutputMatchesOnlyNullAndDoesNotAliasEmptyString() {
        TruncatedText preview = ticket.consume(null);

        assertTrue(ticket.matchesSource(null));
        assertFalse(ticket.matchesSource(""));
        assertFalse(ticket.matchesSource("x"));
        assertSame(preview, ticket.resolveFinal(null));
        assertEquals(1, tokenizer.truncateCalls());

        TruncatedText settledEmpty = ticket.resolveFinal("");
        assertEquals(2, tokenizer.truncateCalls());
        assertEquals("", settledEmpty.text());
        assertFalse(settledEmpty.truncated());
    }

    @Test
    void emptyStringMatchesOnlyEmptyStringAndDoesNotAliasNull() {
        TruncatedText preview = ticket.consume("");

        assertTrue(ticket.matchesSource(""));
        assertFalse(ticket.matchesSource(null));
        assertSame(preview, ticket.resolveFinal(""));
        assertEquals(1, tokenizer.truncateCalls());

        TruncatedText settledNull = ticket.resolveFinal(null);
        assertEquals(2, tokenizer.truncateCalls());
        assertNull(settledNull.text());
        assertFalse(settledNull.truncated());
    }

    /** Clips at the character level and counts how often the ticket asked for it. */
    private static final class CountingTokenizer implements Tokenizer {

        private int truncateCalls;

        int truncateCalls() {
            return truncateCalls;
        }

        @Override
        public TruncatedText truncate(String output, int maxOutput, OutputTruncation truncation) {
            truncateCalls++;
            assertEquals(OutputTruncation.HEAD, truncation, "the ticket must forward the policy it was given");
            if (output == null || output.length() <= maxOutput) {
                return new TruncatedText(output, false, 0, 0);
            }
            return new TruncatedText(output.substring(0, maxOutput), true, output.length(), maxOutput);
        }

        @Override
        public String truncate(String output, int maxOutput) {
            throw new AssertionError("the ticket must ask for the truncation policy, never the two-argument form");
        }

        @Override
        public int count(List<Message> messages) {
            return 0;
        }

        @Override
        public double calcCurrentTokenRatio(List<Message> messages, List<ToolDefinition<?>> tools, int maxTokens) {
            return 0;
        }

        @Override
        public ContextUsageMetric usage(List<Message> messages, List<ToolDefinition<?>> tools, Integer maxTokens) {
            return null;
        }
    }
}
