package com.summit.runtime.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutionContext;
import com.summit.core.tool.ToolExecutionMode;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.workspace.LocalWorkspace;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batch contract of an {@code EXCLUSIVE} call: it may only be the call of its round.
 *
 * <p>The refusal is per call, not per batch — the other calls of the round still run and their
 * results stay usable, while the model is told to issue the exclusive one alone.</p>
 */
class ExclusiveBatchTest {

    private static final String EXCLUSIVE_TOOL = "exclusive_tool";

    @Test
    void anExclusiveCallRunsAloneInItsBatch() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(call("c1", EXCLUSIVE_TOOL, "{}")));

            assertEquals(1, results.size());
            ToolExecuteResult exclusive = results.getFirst();
            assertEquals(ToolCallStatus.COMPLETED, exclusive.getStatus());
            assertTrue(exclusive.isSuccess(), exclusive.getToolOutput());
        }
    }

    @Test
    void anExclusiveCallSharingItsBatchWithAnotherCallIsRejectedWhileTheOtherCallStillRuns() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(
                    call("c1", "read_file", "{}"), call("c2", EXCLUSIVE_TOOL, "{}")));

            assertEquals(2, results.size());
            ToolExecuteResult read = results.getFirst();
            assertTrue(read.isSuccess(), read.getToolOutput());
            assertEquals(ToolCallStatus.COMPLETED, read.getStatus());

            ToolExecuteResult exclusive = results.getLast();
            assertEquals(ToolCallStatus.REJECTED, exclusive.getStatus());
            String message = exclusive.getToolOutput();
            assertTrue(message.contains("must be the only call in its tool batch"), message);
            assertTrue(message.contains("batch carries 2 calls"), message);
        }
    }

    @Test
    void twoExclusiveCallsInOneBatchAreBothRejected() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(
                    call("c1", EXCLUSIVE_TOOL, "{}"), call("c2", EXCLUSIVE_TOOL, "{}")));

            assertEquals(2, results.size());
            assertTrue(results.stream().allMatch(result -> result.getStatus() == ToolCallStatus.REJECTED),
                    "naming it twice means it was not the only call");
        }
    }

    private static ToolExecuteCommand command(ToolCallRequest... calls) {
        return ToolExecuteCommand.builder()
                .executionId("exec-1")
                .workspace(new LocalWorkspace("ws-1", "."))
                .toolSpec(ToolSpec.builder().toolList(List.of("read_file", EXCLUSIVE_TOOL)).build())
                .requests(List.of(calls))
                .build();
    }

    private static ToolCallRequest call(String id, String name, String arguments) {
        return new ToolCallRequest(id, name, 0, arguments);
    }

    private static DefaultToolExecutionManager manager() {
        ToolDefinition<ToolExecutor> readFile = ToolDefinition.<ToolExecutor>builder()
                .id("read_file").name("read_file").maxOutput(1000).timeout(5_000L)
                .parametersJsonSchema("{\"type\":\"object\"}")
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
        ToolDefinition<ToolExecutor> exclusive = ToolDefinition.<ToolExecutor>builder()
                .id(EXCLUSIVE_TOOL).name(EXCLUSIVE_TOOL).maxOutput(1000).timeout(5_000L)
                .parametersJsonSchema("{\"type\":\"object\"}")
                .hasSideEffects(false)
                .executionMode(ToolExecutionMode.EXCLUSIVE)
                .executor(execution -> ToolExecuteResult.success("done"))
                .build();

        return new DefaultToolExecutionManager(
                ToolExecutionContext.builder()
                        .toolRegistry(new ToolRegistry(List.of(readFile, exclusive)))
                        .runtimeEventPublisher(new RuntimeEventPublisher(List.of()))
                        .build(),
                invocation -> invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext()),
                List.of());
    }
}
