package com.summit.runtime.tool;

import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.ToolCallEndEvent;
import com.summit.core.runtime.RuntimeEnvironment;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.*;
import com.summit.core.agent.ToolSpec;
import com.summit.runtime.loop.DefaultLoopInterceptorProcessor;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultToolExecutionManagerPromiseTest {

    @Test
    void policySuccessBypassesExecutor() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        ToolDefinition<?> tool = ToolDefinition.builder().id("write").name("write").maxOutput(100)
                .timeout(0L).concurrentPolicy(ConcurrentPolicy.SERIAL)
                .executor(execution -> { calls.incrementAndGet(); return ToolExecuteResult.success("written"); }).build();
        var context = ToolExecutionContext.builder().toolRegistry(new ToolRegistry(List.of(tool)))
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of())).build();
        // The whitelist is an allow-list with no implicit default, so the tool under test is named
        // explicitly — this case is about policy bypass, not about admission.
        ToolExecuteCommand command = ToolExecuteCommand.builder()
                .requests(List.of(new ToolCallRequest("c", "write", 0, "{}")))
                .executionId("e")
                .workspace(workspace())
                .toolSpec(ToolSpec.builder().toolList(List.of("write")).build())
                .responseId("1234567890123456789")
                .build();
        for (boolean bypass : List.of(true, false)) {
            List<LoopInterceptor> interceptors = bypass
                    ? List.of(ToolPhaseStubs.before(0, call -> ToolExecuteResult.success("cached"))) : List.of();
            try (var manager = new DefaultToolExecutionManager(context,
                    new DefaultLoopInterceptorProcessor(interceptors))) {
                assertEquals(bypass ? "cached" : "written", manager.execute(command).getFirst().getToolOutput());
            }
        }
        assertEquals(1, calls.get());
    }

    @Test
    void preservesPromiseAndPublishesPromisedStatus() {
        AtomicReference<ToolCallStatus> publishedStatus = new AtomicReference<>();
        RuntimeListener listener = new RuntimeListener() {
            @Override public int order() { return 0; }
            @Override
            public void onToolCallOutput(ToolCallEndEvent event) {
                publishedStatus.set(event.resultStatus());
            }
        };
        ToolDefinition<?> definition = ToolDefinition.builder()
                .id("choice")
                .name("choice")
                .maxOutput(1000)
                .timeout(0L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .executor(execution -> ToolExecuteResult.err("executor must not be invoked"))
                .build();
        ToolRegistry registry = new ToolRegistry(List.of(definition));
        ToolExecutionContext context = ToolExecutionContext.builder()
                .toolRegistry(registry)
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of(listener)))
                .build();

        try (DefaultToolExecutionManager manager = new DefaultToolExecutionManager(
                context,
                new DefaultLoopInterceptorProcessor(List.of(
                        ToolPhaseStubs.before(0, call -> ToolExecuteResult.promise("waiting")))))) {
            List<ToolExecuteResult> results = manager.execute(ToolExecuteCommand.builder()
                    .requests(List.of(new ToolCallRequest("call-1", "choice", 0, "{}")))
                    .executionId("execution-1")
                    .workspace(workspace())
                    .toolSpec(ToolSpec.builder().toolList(List.of("choice")).build())
                    .responseId("1234567890123456789")
                    .build());

            assertEquals(1, results.size());
            assertTrue(results.getFirst().isPromise());
            assertEquals("call-1", results.getFirst().getId());
            assertEquals(ToolCallStatus.PROMISED, publishedStatus.get());
        }
    }

    private Workspace workspace() {
        return new Workspace() {
            @Override
            public String id() {
                return "workspace-1";
            }

            @Override
            public RuntimeEnvironment runtimeEnvironment() {
                return null;
            }

            @Override
            public String workDir() {
                return ".";
            }

            @Override
            public Path resolve(String path) {
                return Path.of(path);
            }
        };
    }
}
