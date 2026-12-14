package com.summit.runtime.conversation;

import com.summit.core.compact.TokenEstimator;
import com.summit.core.conversation.message.Message;
import com.summit.core.runtime.BoundedOutputBuffer;
import com.summit.core.runtime.OutputBudget;
import com.summit.core.runtime.OutputCaptureBuffer;
import com.summit.core.runtime.OutputRetention;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.ProcessRunner;
import com.summit.core.runtime.workspace.WorkspaceCommands.CommandResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TokenBoundedOutputBufferTest {

    @Test
    void headTailTokenBufferRetainsHeadAndTailWithinTokenBudget() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        OutputCaptureBuffer buffer = OutputCaptureBuffer.create(
                OutputBudget.tokens(300, tokenizer),
                OutputRetention.headAndTail(0.2d));

        buffer.append("HEAD_01\nHEAD_02\n");
        for (int i = 0; i < 60; i++) {
            buffer.append("mid-" + i + "-" + "m".repeat(40) + "\n");
        }
        buffer.append("TAIL_LAST_LINE\n");

        assertTrue(buffer.isTruncated());
        String snap = buffer.snapshot();
        assertTrue(tokenizer.countText(snap) <= 300, "retained tokens must stay <= 300: " + tokenizer.countText(snap));
        assertTrue(snap.startsWith("HEAD_01\n"), snap);
        assertTrue(snap.endsWith("TAIL_LAST_LINE\n"), snap);
        assertTrue(snap.contains("[OUTPUT_TRUNCATED:"), snap);
        int first = snap.indexOf("[OUTPUT_TRUNCATED:");
        assertEquals(-1, snap.indexOf("[OUTPUT_TRUNCATED:", first + 1), "must not emit duplicate markers");
    }

    @Test
    void subAdditiveBpeCalibrationPreventsFalseTruncationWhenTotalActuallyFits() {
        // Simulate BPE sub-additivity: each chunk costs 6 tokens on its own, but joined text costs 10.
        DefaultTokenizer tokenizer = new DefaultTokenizer(new TokenEstimator() {
            @Override
            public int estimateText(String text) {
                if (text == null || text.isEmpty()) return 0;
                return text.length() <= 10 ? 6 : 10;
            }

            @Override
            public int estimateMessages(List<Message> messages) {
                return 0;
            }
        });
        OutputCaptureBuffer buffer = OutputCaptureBuffer.create(
                OutputBudget.tokens(12, tokenizer),
                OutputRetention.headAndTail(0.2d));

        buffer.append("1234567890"); // 6 tokens -> fills head (>=2)
        buffer.append("abcdefghij"); // 6 tokens -> sum = 12 (<=12)
        buffer.append("klmnopqrst"); // 6 tokens -> sum = 18 > 12, calibrated joined length 30 -> 10 <= 12!

        assertFalse(buffer.isTruncated());
        assertEquals("1234567890abcdefghijklmno" + "pqrst", buffer.snapshot());
    }

    @Test
    void tailAndHeadAndZeroTokenModesBehaveAsSpecified() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());

        OutputCaptureBuffer zero = OutputCaptureBuffer.create(OutputBudget.tokens(0, tokenizer), OutputRetention.head());
        zero.append("abc");
        assertTrue(zero.isTruncated());
        assertEquals("", zero.snapshot());

        OutputCaptureBuffer headOnly = OutputCaptureBuffer.create(OutputBudget.tokens(60, tokenizer), OutputRetention.head());
        headOnly.append("FIRST_LINE\n" + "x".repeat(200) + "\nLAST_LINE");
        assertTrue(headOnly.isTruncated());
        assertTrue(tokenizer.countText(headOnly.snapshot()) <= 60);
        assertTrue(headOnly.snapshot().startsWith("FIRST_LINE"));
        assertFalse(headOnly.snapshot().contains("LAST_LINE"));

        OutputCaptureBuffer tailOnly = OutputCaptureBuffer.create(OutputBudget.tokens(60, tokenizer), OutputRetention.tail());
        tailOnly.append("FIRST_LINE\n" + "x".repeat(200) + "\nLAST_LINE");
        assertTrue(tailOnly.isTruncated());
        assertTrue(tokenizer.countText(tailOnly.snapshot()) <= 60);
        assertFalse(tailOnly.snapshot().contains("FIRST_LINE"));
        assertTrue(tailOnly.snapshot().endsWith("LAST_LINE"));
    }

    @Test
    void processRunnerSupportsTokenBudgetEndToEnd(@TempDir Path tempDir) throws Exception {
        Path probe = tempDir.resolve("TokenProbe.java");
        Files.writeString(probe, """
                public class TokenProbe {
                    public static void main(String[] args) {
                        System.out.println("PROC_HEAD");
                        for (int i = 0; i < 60; i++) {
                            System.out.println("mid-" + i + "-" + "x".repeat(30));
                        }
                        System.out.print("PROC_TAIL");
                    }
                }
                """, StandardCharsets.UTF_8);
        DefaultTokenizer tokenizer = new DefaultTokenizer(charCountEstimator());
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        String javaBin = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        CommandResult result = ProcessRunner.run(ProcessCommand.builder(javaBin, probe.toString())
                .timeout(Duration.ofSeconds(15))
                .outputBudget(OutputBudget.tokens(300, tokenizer))
                .outputRetention(OutputRetention.headAndTail(0.2d))
                .build());

        assertEquals(0, result.exitCode());
        assertTrue(result.truncated());
        assertTrue(tokenizer.countText(result.output()) <= 300);
        assertTrue(result.output().startsWith("PROC_HEAD"), result.output());
        assertTrue(result.output().endsWith("PROC_TAIL"), result.output());
        assertTrue(result.output().contains("[OUTPUT_TRUNCATED:"), result.output());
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
