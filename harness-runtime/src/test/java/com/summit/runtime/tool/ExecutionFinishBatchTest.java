package com.summit.runtime.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.tool.ExecutionFinishTool;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutionContext;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.workspace.LocalWorkspace;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batch contract of the finish entry: it ends the run only when it is the only call of the round.
 *
 * <p>The fixture registers nothing named {@code execution_finish} on purpose — the entry resolves
 * from the framework definition, so these cases also pin that a run whose registry was never wired
 * with it can still be finished.</p>
 */
class ExecutionFinishBatchTest {

    @Test
    void theFinishEntryResolvesFromTheFrameworkAndRunsAlone() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(call("c1", ExecutionFinishTool.NAME, "{}")));

            assertEquals(1, results.size());
            ToolExecuteResult finish = results.getFirst();
            assertTrue(finish.isFinish(), "the registry holds no such tool: the framework definition answered");
            assertEquals(ToolCallStatus.COMPLETED, finish.getStatus());
            assertEquals(ExecutionFinishTool.OUTPUT, finish.getToolOutput());
        }
    }

    @Test
    void aFinishCallSharingItsBatchWithAnotherCallIsRejectedWhileTheOtherCallStillRuns() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(
                    call("c1", "read_file", "{}"), call("c2", ExecutionFinishTool.NAME, "{}")));

            assertEquals(2, results.size());
            ToolExecuteResult read = results.getFirst();
            assertTrue(read.isSuccess(), read.getToolOutput());
            assertEquals(ToolCallStatus.COMPLETED, read.getStatus());
            assertFalse(read.isFinish());

            ToolExecuteResult finish = results.getLast();
            assertEquals(ToolCallStatus.REJECTED, finish.getStatus());
            assertFalse(finish.isFinish(), "a refused finish call must not end the run");
            String message = finish.getToolOutput();
            assertTrue(message.contains("must be the only call in its tool batch"), message);
            assertTrue(message.contains("batch carries 2 calls"), message);
        }
    }

    @Test
    void twoFinishCallsInOneBatchAreBothRejected() {
        try (DefaultToolExecutionManager manager = manager()) {
            List<ToolExecuteResult> results = manager.execute(command(
                    call("c1", ExecutionFinishTool.NAME, "{}"), call("c2", ExecutionFinishTool.NAME, "{}")));

            assertEquals(2, results.size());
            assertTrue(results.stream().noneMatch(ToolExecuteResult::isFinish), "no call of the batch ends the run");
            assertTrue(results.stream().allMatch(result -> result.getStatus() == ToolCallStatus.REJECTED),
                    "naming it twice means it was not the only call");
        }
    }

    private static ToolExecuteCommand command(ToolCallRequest... calls) {
        return ToolExecuteCommand.builder()
                .executionId("exec-1")
                .workspace(new LocalWorkspace("ws-1", "."))
                .toolSpec(ToolSpec.builder().toolList(List.of("read_file")).build())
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

        return new DefaultToolExecutionManager(
                ToolExecutionContext.builder()
                        .toolRegistry(new ToolRegistry(List.of(readFile)))
                        .runtimeEventPublisher(new RuntimeEventPublisher(List.of()))
                        .build(),
                invocation -> invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext()),
                List.of());
    }
}
