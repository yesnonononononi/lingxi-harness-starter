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
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutionPolicy;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.workspace.LocalWorkspace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolArgumentContractPolicyTest {

    private static final String SCHEMA = """
            {"type":"object","properties":{
              "path":{"type":"string"},
              "mode":{"type":"string","enum":["read","write"]},
              "paths":{"type":"array","items":{"type":"string"},"minItems":1}
            },"required":["path","mode"]}
            """;

    /** The same contract with the root closed, so an undeclared name is a broken promise too. */
    private static final String CLOSED_SCHEMA = """
            {"type":"object","properties":{
              "path":{"type":"string"},
              "mode":{"type":"string","enum":["read","write"]}
            },"required":["path","mode"],"additionalProperties":false}
            """;

    @Test
    void aCallBreakingTheDeclaredContractIsRejectedWithoutEnteringTheInterceptorsOrTheExecutor() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolCallStartEvent> starts = new ArrayList<>();
        List<ToolCallEndEvent> ends = new ArrayList<>();

        List<ToolExecuteResult> results = manager(executed, starts, ends)
                .execute(command("{\"mode\":\"append\",\"paths\":[]}"));

        assertFalse(results.getFirst().isSuccess());
        assertFalse(executed.get(), "a rejected call must never reach the executor");
        assertTrue(starts.isEmpty(), "a rejected call never enters the interceptor chain");
        assertEquals(ToolCallStatus.REJECTED, ends.getFirst().getResultStatus());

        String message = ends.getFirst().getOutput();
        assertTrue(message.contains("path is required"), message);
        assertTrue(message.contains("mode must be one of [read, write]"), message);
        assertTrue(message.contains("paths must contain at least 1 item(s)"), message);
    }

    @Test
    void aCallKeepingTheContractRunsAndLenientlyFormattedArgumentsCount() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolExecuteResult> results = manager(executed, new ArrayList<>(), new ArrayList<>())
                .execute(command("```json\n{\"path\": 'a.txt', \"mode\": \"write\"}\n```"));

        assertTrue(results.getFirst().isSuccess(), results.getFirst().getToolOutput());
        assertTrue(executed.get());
    }

    @Test
    void aWronglyTypedArgumentIsRejectedBeforeTheExecutor() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolCallEndEvent> ends = new ArrayList<>();

        manager(executed, new ArrayList<>(), ends)
                .execute(command("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":\"a.txt\"}"));

        assertFalse(executed.get(), "a rejected call must never reach the executor");
        assertEquals(ToolCallStatus.REJECTED, ends.getFirst().getResultStatus());
        assertTrue(ends.getFirst().getOutput().contains("paths must be of type array"), ends.getFirst().getOutput());
    }

    @Test
    void anUndeclaredNameIsRejectedWhereTheRootClosedTheObject() {
        AtomicBoolean executed = new AtomicBoolean(false);
        List<ToolCallEndEvent> ends = new ArrayList<>();

        manager(executed, new ArrayList<>(), ends, CLOSED_SCHEMA)
                .execute(command("{\"path\":\"a.txt\",\"mode\":\"read\",\"extra\":1}"));

        assertFalse(executed.get());
        assertEquals(ToolCallStatus.REJECTED, ends.getFirst().getResultStatus());
        assertTrue(ends.getFirst().getOutput().contains("undeclared names [extra]"), ends.getFirst().getOutput());
    }

    @Test
    void aMalformedCallIsRefusedBeforeAnyPolicyThatWouldAskTheUser() {
        AtomicBoolean executed = new AtomicBoolean(false);
        AtomicBoolean approvalConsulted = new AtomicBoolean(false);

        // Stands in for an application policy that spends the user's attention on a decision card.
        // Its order is the band a real approval policy uses, so this proves the contract is settled
        // before that band rather than after it.
        ToolExecutionPolicy attentionSpendingPolicy = new ToolExecutionPolicy() {
            @Override
            public int order() {
                return -800;
            }

            @Override
            public ToolExecuteResult beforeExecution(ToolExecution execution) {
                approvalConsulted.set(true);
                return ToolExecuteResult.promise("awaiting approval");
            }
        };

        List<ToolExecuteResult> results = manager(executed, new ArrayList<>(), new ArrayList<>(),
                List.of(attentionSpendingPolicy))
                .execute(command("{\"mode\":\"append\"}"));

        assertFalse(results.getFirst().isSuccess());
        assertFalse(approvalConsulted.get(),
                "a call that breaks its own schema must be refused before the user is asked anything");
        assertFalse(executed.get());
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
        return manager(executed, starts, ends, SCHEMA);
    }

    private static DefaultToolExecutionManager manager(AtomicBoolean executed,
                                                       List<ToolCallStartEvent> starts,
                                                       List<ToolCallEndEvent> ends,
                                                       String schema) {
        return manager(executed, starts, ends, schema, List.of());
    }

    private static DefaultToolExecutionManager manager(AtomicBoolean executed,
                                                       List<ToolCallStartEvent> starts,
                                                       List<ToolCallEndEvent> ends,
                                                       List<ToolExecutionPolicy> others) {
        return manager(executed, starts, ends, SCHEMA, others);
    }

    private static DefaultToolExecutionManager manager(AtomicBoolean executed,
                                                       List<ToolCallStartEvent> starts,
                                                       List<ToolCallEndEvent> ends,
                                                       String schema,
                                                       List<ToolExecutionPolicy> others) {
        ToolDefinition<?> tool = ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(1000).timeout(5L)
                .parametersJsonSchema(schema)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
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
                java.util.stream.Stream.concat(
                                java.util.stream.Stream.of(new ToolArgumentContractPolicy()),
                                others.stream())
                        .toList());
    }
}
