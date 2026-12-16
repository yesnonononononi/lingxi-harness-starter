package com.summit.kernel.tools.finish;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutionContext;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolRegistry;
import com.summit.core.tool.ToolResultType;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.tool.DefaultToolExecutionManager;
import com.summit.runtime.tool.DefaultToolInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionFinishToolTest {

    private final ExecutionFinishTool tool = new ExecutionFinishTool();

    @Test
    void returnsAFinishResultWithoutReadingAnyArgument() {
        ToolExecuteResult result = tool.execute(ToolExecution.builder().executionId("test").args("{}").build());

        assertTrue(result.isSuccess());
        assertTrue(result.isFinish());
        assertFalse(result.isPromise());
        assertEquals(ToolResultType.FINISH, result.getToolResultType());
        assertEquals(ExecutionFinishTool.OUTPUT, result.getToolOutput());
        assertFalse(tool.requiresWorkspace(), "ending the loop needs no workspace");
    }

    @Test
    void finishResultTravelsThroughTheToolPipelineUnderAnEmptyWhitelist() {
        ToolDefinition<ExecutionFinishTool> definition = new ExecutionFinishToolAutoConfiguration()
                .executionFinishToolDefinition();
        ToolExecutionContext context = ToolExecutionContext.builder()
                .toolRegistry(new ToolRegistry(List.of(definition)))
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of())).build();
        DefaultToolInterceptor outputLimiter = new DefaultToolInterceptor(new DefaultTokenizer());
        try (DefaultToolExecutionManager manager = new DefaultToolExecutionManager(context,
                invocation -> {
                    Object result = invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext());
                    outputLimiter.after(invocation, result);
                    return result;
                }, List.of())) {
            ToolExecuteResult result = manager.execute(ToolExecuteCommand.builder()
                    .requests(List.of(new ToolCallRequest("call", ExecutionFinishTool.NAME, 0, "{}")))
                    .executionId("test")
                    .attributes(Map.of())
                    .eventMetaData(Map.of())
                    .toolSpec(ToolSpec.builder().toolList(List.of()).build())
                    .responseId("1234567890123456789")
                    .build()).getFirst();

            assertTrue(result.isSuccess(), result.getToolOutput());
            assertTrue(result.isFinish(), "the result type is what the loop acts on");
            assertEquals(ToolCallStatus.COMPLETED, result.getStatus());
            assertEquals("call", result.getId());
        }
    }

    @Test
    void bindsPropertiesAndRegistersTheDefaultEntry() {
        try (AnnotationConfigApplicationContext context = context(Map.of())) {
            context.refresh();
            ToolDefinition<?> definition = context.getBean("executionFinishToolDefinition", ToolDefinition.class);

            assertEquals(ExecutionFinishTool.NAME, definition.name());
            assertEquals(ConcurrentPolicy.CONCURRENT, definition.concurrentPolicy());
            assertFalse(definition.hasSideEffects());
            assertTrue(definition.readOnly());
            assertInstanceOf(ExecutionFinishTool.class, definition.executor());
            assertFalse(definition.executor().requiresWorkspace());
            assertTrue(definition.visibleToModel(null), "a kernel tool needs no whitelist entry");
            assertTrue(context.getBean(ExecutionFinishToolProperties.class).isEnabled());
        }
    }

    @Test
    void disablingTheEntryRemovesItsDefinition() {
        try (AnnotationConfigApplicationContext context = context(Map.of(
                "lingxi.agent.runtime.tool.execution-finish.enabled", false))) {
            context.refresh();
            assertFalse(context.containsBean("executionFinishToolDefinition"));
        }
    }

    @Test
    void applicationDefinitionReplacesTheDefault() {
        try (AnnotationConfigApplicationContext context = context(Map.of())) {
            ToolDefinition<ToolExecutor> replacement = ToolDefinition.<ToolExecutor>builder()
                    .id(ExecutionFinishTool.NAME).name(ExecutionFinishTool.NAME)
                    .executor(call -> ToolExecuteResult.finish("business completion"))
                    .maxOutput(999).timeout(1L).build();
            context.registerBean("executionFinishToolDefinition", ToolDefinition.class, () -> replacement);
            context.refresh();

            assertSame(replacement, context.getBean("executionFinishToolDefinition"));
            assertEquals(1, context.getBeansOfType(ToolDefinition.class).size());
        }
    }

    @Test
    void autoConfigurationIsPublished() throws Exception {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertNotNull(stream);
            assertTrue(new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .contains(ExecutionFinishToolAutoConfiguration.class.getName()));
        }
    }

    private AnnotationConfigApplicationContext context(Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.register(ExecutionFinishToolAutoConfiguration.class);
        return context;
    }
}
