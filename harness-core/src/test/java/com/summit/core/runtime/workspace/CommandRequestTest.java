package com.summit.core.runtime.workspace;

import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.message.Message;
import com.summit.core.runtime.OutputBudget;
import com.summit.core.runtime.OutputRetention;
import com.summit.core.runtime.ProcessCommand;
import com.summit.core.runtime.ProcessOutputListener;
import com.summit.core.tool.ToolDefinition;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class CommandRequestTest {
    private final ProcessOutputListener listener = text -> { };

    @Test
    void everyOptionReachesTheProcessCommand() {
        CommandRequest request = CommandRequest.builder("echo hi")
                .shell(ShellType.PWSH)
                .workDir("D:/workspace")
                .charset(StandardCharsets.UTF_16LE)
                .timeout(Duration.ofSeconds(7))
                .maxOutputChars(2048)
                .outputRetention(OutputRetention.headAndTail(0.25d))
                .outputListener(listener)
                .build();

        ProcessCommand command = request.toProcessCommand(List.of("pwsh", "-c", "echo hi"));

        assertEquals(List.of("pwsh", "-c", "echo hi"), command.argv());
        assertEquals("D:/workspace", command.workDir());
        assertSame(StandardCharsets.UTF_16LE, command.charset());
        assertEquals(Duration.ofSeconds(7), command.timeout());
        assertEquals(2048, command.maxOutputChars());
        assertEquals(OutputRetention.headAndTail(0.25d), command.outputRetention());
        assertSame(listener, command.outputListener());
    }

    @Test
    void copiedRequestsKeepTheListener() {
        CommandRequest request = CommandRequest.builder("echo hi").outputListener(listener).build();

        assertSame(listener, request.withWorkDir("D:/elsewhere").outputListener());
        assertSame(listener, request.withMaxOutputChars(16).toProcessCommand(List.of("echo")).outputListener());
        assertEquals(OutputRetention.tail(), request.withOutputRetention(OutputRetention.tail()).outputRetention());
        assertSame(listener, request.withWorkDir("D:/elsewhere").toProcessCommand(List.of("echo")).outputListener());
        assertNull(CommandRequest.builder("echo hi").build().withOutputListener(null).outputListener());
        assertEquals(OutputRetention.HEAD, CommandRequest.builder("echo hi").build().outputRetention());
    }

    @Test
    void aRequestWithoutListenerStreamsNothing() {
        assertNull(CommandRequest.builder("echo hi").build().toProcessCommand(new ArrayList<>(List.of("echo")))
                .outputListener());
    }

    @Test
    void tokenOutputBudgetPropagatesThroughCopiesAndToProcessCommand() {
        Tokenizer tokenizer = new Tokenizer() {
            @Override public int count(List<Message> messages) { return 0; }
            @Override public String truncate(String output, int maxOutput) { return output; }
            @Override public double calcCurrentTokenRatio(List<Message> m, List<ToolDefinition<?>> t, int max) { return 0; }
            @Override public ContextUsageMetric usage(List<Message> m, List<ToolDefinition<?>> t, Integer max) { return null; }
        };
        OutputBudget tokenBudget = OutputBudget.tokens(2500, tokenizer);
        CommandRequest request = CommandRequest.builder("echo hi")
                .outputBudget(tokenBudget)
                .outputRetention(OutputRetention.headAndTail(0.2d))
                .build();

        assertEquals(tokenBudget, request.outputBudget());
        assertEquals(Long.MAX_VALUE, request.maxOutputChars());
        assertEquals(tokenBudget, request.withWorkDir("D:/other").outputBudget());
        assertEquals(tokenBudget, request.withOutputRetention(OutputRetention.tail()).outputBudget());
        assertEquals(OutputBudget.chars(64), request.withOutputBudget(OutputBudget.chars(64)).outputBudget());

        ProcessCommand processCommand = request.toProcessCommand(List.of("echo", "hi"));
        assertEquals(tokenBudget, processCommand.outputBudget());
        assertEquals(Long.MAX_VALUE, processCommand.maxOutputChars());
    }
}
