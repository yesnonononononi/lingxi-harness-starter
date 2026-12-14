package com.summit.runtime.conversation;

import com.summit.core.compact.TokenEstimator;
import com.summit.core.compact.TruncatedText;
import com.summit.core.conversation.message.Message;
import com.summit.core.runtime.BoundedOutputBuffer;
import com.summit.core.runtime.OutputRetention;
import com.summit.core.tool.OutputTruncation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Output budget semantics: {@code HEAD} preserves prefix within budget and {@code HEAD_TAIL}
 * preserves head + tail around an explicit omission marker within budget.
 */
class DefaultTokenizerTruncateTest {

    private static final String MARKER = "\n...[OUTPUT_TRUNCATED]...";

    @Test
    void outputWithinTheBudgetIsReturnedUnchanged() {
        String output = "short output";

        assertSame(output, new DefaultTokenizer().truncate(output, 100));
        TruncatedText detailed = new DefaultTokenizer().truncate(output, 100, OutputTruncation.HEAD_TAIL);
        assertSame(output, detailed.text());
        assertFalse(detailed.truncated());
    }

    @Test
    void oversizedOutputKeepsOnlyThePrefixWithinTotalTokenBudget() {
        String output = "A".repeat(600) + "TAIL_MARKER";
        DefaultTokenizer tokenizer = new DefaultTokenizer();

        String truncated = tokenizer.truncate(output, 100);

        assertTrue(tokenizer.countText(truncated) <= 100, "retained output must fit inside maxOutput");
        assertTrue(truncated.endsWith(MARKER));
        assertTrue(truncated.startsWith("A".repeat(200)));
        assertFalse(truncated.contains("TAIL_MARKER"), "the tail must be dropped, not kept after the marker");
    }

    @Test
    void budgetFollowsTheInjectedEstimatorIncludingMarkerCost() {
        // One char per token: 100-token budget deducts the 24-char marker and leaves 76 chars.
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        String output = "B".repeat(500);

        String truncated = tokenizer.truncate(output, 100);
        assertEquals("B".repeat(100 - MARKER.length()) + MARKER, truncated);
        assertTrue(tokenizer.countText(truncated) <= 100);
    }

    @Test
    void headTailPreservesTwentyPercentHeadAndEightyPercentTailAlongLineBoundaries() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 40; i++) {
            sb.append(String.format("line-%02d: ", i)).append("x".repeat(40)).append('\n');
        }
        String output = sb.toString();

        int budget = 500;
        TruncatedText clipped = tokenizer.truncate(output, budget, OutputTruncation.headAndTail(0.2d));

        assertTrue(clipped.truncated());
        assertTrue(clipped.retainedTokens() <= budget);
        assertTrue(tokenizer.countText(clipped.text()) <= budget);
        assertTrue(clipped.text().startsWith("line-01:"), clipped.text());
        assertTrue(clipped.text().contains("line-40:"), clipped.text());
        assertTrue(clipped.text().contains("[OUTPUT_TRUNCATED:"), clipped.text());

        int markerStart = clipped.text().indexOf("\n...[OUTPUT_TRUNCATED:");
        int markerEnd = clipped.text().indexOf("]...\n", markerStart) + 5;
        String keptHead = clipped.text().substring(0, markerStart);
        String keptTail = clipped.text().substring(markerEnd);
        assertTrue(keptTail.length() > keptHead.length() * 2,
                "80% tail should substantially exceed 20% head: head=" + keptHead.length() + ", tail=" + keptTail.length());
        assertTrue(keptTail.startsWith("line-"), "tail should snap to a clean line start: " + keptTail);
    }

    @Test
    void headTailHandlesAsymmetricTokenDensityAndPreSplitBufferMarkers() {
        // Simulate mixed ASCII head (4 chars/token) and dense CJK/symbol tail (1 char/token).
        DefaultTokenizer tokenizer = new DefaultTokenizer(new TokenEstimator() {
            @Override
            public int estimateText(String text) {
                int tokens = 0;
                for (int i = 0; i < text.length(); i++) {
                    tokens += text.charAt(i) > 127 ? 2 : 1;
                }
                return Math.max(text.isEmpty() ? 0 : 1, (tokens + 1) / 2);
            }

            @Override
            public int estimateMessages(List<Message> messages) {
                return 0;
            }
        });

        BoundedOutputBuffer buffer = new BoundedOutputBuffer(600, OutputRetention.headAndTail(0.2d));
        buffer.append("BOOT_OK_ASCII_LINE\n".repeat(10));
        buffer.append("M".repeat(2000));
        buffer.append("\n严重错误: 堆内存溢出异常栈尾".repeat(20));

        TruncatedText clipped = tokenizer.truncate(buffer.snapshot(), 220, OutputTruncation.HEAD_TAIL);

        assertTrue(clipped.truncated());
        assertTrue(tokenizer.countText(clipped.text()) <= 220);
        assertTrue(clipped.text().startsWith("BOOT_OK_ASCII_LINE"));
        assertTrue(clipped.text().contains("严重错误: 堆内存溢出异常栈尾"));
        int firstMarker = clipped.text().indexOf("[OUTPUT_TRUNCATED:");
        assertTrue(firstMarker > 0);
        assertEquals(-1, clipped.text().indexOf("[OUTPUT_TRUNCATED:", firstMarker + 1),
                "pre-split omission marker must be merged rather than duplicated");
    }

    @Test
    void tinyBudgetFallsBackWithoutNegativeBudgetAndEmptyStaysEmpty() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        TruncatedText tiny = tokenizer.truncate("Z".repeat(200), 10, OutputTruncation.HEAD_TAIL);
        assertTrue(tiny.truncated());
        assertTrue(tiny.text().contains("[OUTPUT_TRUNCATED]"));

        assertEquals("", tokenizer.truncate("", 10));
        assertNull(tokenizer.truncate(null, 10));
    }

    @Test
    void tailModeRetainsSuffixAlongLineBoundariesWithinBudget() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            sb.append(String.format("line-%02d: ", i)).append("z".repeat(20)).append('\n');
        }
        TruncatedText clipped = tokenizer.truncate(sb.toString(), 180, OutputTruncation.tail());

        assertTrue(clipped.truncated());
        assertTrue(tokenizer.countText(clipped.text()) <= 180);
        assertTrue(clipped.text().startsWith("...[OUTPUT_TRUNCATED]...\n"), clipped.text());
        assertFalse(clipped.text().contains("line-01:"), clipped.text());
        assertTrue(clipped.text().contains("line-30:"), clipped.text());
    }

    private static TokenEstimator charCountEstimator() {
        return new TokenEstimator() {
            @Override
            public int estimateText(String text) {
                return text == null ? 0 : text.length();
            }

            @Override
            public int estimateMessages(List<Message> messages) {
                return 0;
            }
        };
    }
}
