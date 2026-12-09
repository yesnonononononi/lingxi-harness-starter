package com.summit.runtime.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.ToolCallEndEvent;
import com.summit.core.conversation.event.ToolCallStartEvent;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutionContext;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.workspace.LocalWorkspace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolArgumentValidatorPolicyTest {

    @Test
    void aCallOmittingARequiredArgumentIsRejectedWithoutEnteringTheInterceptorsOrTheExecutor() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolCallStartEvent> starts = new ArrayList<>();
        List<ToolCallEndEvent> ends = new ArrayList<>();

        List<ToolExecuteResult> results = manager(executed, starts, ends).execute(command("{}"));

        assertFalse(results.getFirst().isSuccess());
        assertFalse(executed.get(), "a rejected call must never reach the executor");
        assertTrue(starts.isEmpty(), "a rejected call never enters the interceptor chain");
        assertEquals(ToolCallStatus.REJECTED, ends.getFirst().getResultStatus());
        assertTrue(ends.getFirst().getOutput().contains("path"), ends.getFirst().getOutput());
    }

    @Test
    void satisfiedArgumentsRunAndLenientlyFormattedArgumentsCount() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolExecuteResult> results = manager(executed, new ArrayList<>(), new ArrayList<>())
                .execute(command("```json\n{\"path\": \"a.txt\"}\n```"));

        assertTrue(results.getFirst().isSuccess(), results.getFirst().getToolOutput());
        assertTrue(executed.get());
    }

    private static ToolExecuteCommand command(String args) {
        return ToolExecuteCommand.builder()
                .executionId("exec-1")
                .workspace(new LocalWorkspace("ws-1", "."))
                .toolSpec(ToolSpec.builder().toolList(List.of("read_file")).build())
                .requests(List.of(new ToolCallRequest("c1", "read_file", 0, args)))
                .build();
    }

    private static DefaultToolExecutionManager manager(AtomicBoolean executed,
                                                       List<ToolCallStartEvent> starts,
                                                       List<ToolCallEndEvent> ends) {
        ToolDefinition<?> tool = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(1000).timeout(5L)
                .requiredArgs(new String[]{"path"})
                .concurrentPolicy(ConcurrentPolicy.READ_ONLY)
                .executor(exec -> {
                    executed.set(true);
                    return ToolExecuteResult.success("ok");
                })
                .build();

        RuntimeEventPublisher publisher = new RuntimeEventPublisher(List.of()) {
            @Override
            public void onToolCall(ToolCallStartEvent event) {
                starts.add(event);
            }

            @Override
            public void onToolCallOutput(ToolCallEndEvent event) {
                ends.add(event);
            }
        };

        return new DefaultToolExecutionManager(
                ToolExecutionContext.builder()
                        .toolRegistry(new ToolRegistry(List.of(tool)))
                        .runtimeEventPublisher(publisher)
                        .build(),
                invocation -> invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext()),
                List.of(new ToolArgumentValidatorPolicy()));
    }
}
