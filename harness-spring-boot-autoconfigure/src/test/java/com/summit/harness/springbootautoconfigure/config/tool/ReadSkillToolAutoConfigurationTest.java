package com.summit.harness.springbootautoconfigure.config.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.conf.SkillConfig;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.tool.*;
import com.summit.harness.springbootautoconfigure.properties.tool.ReadSkillToolProperties;
import com.summit.kernel.tools.skill.ReadSkillTool;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.DefaultLoopInterceptorProcessor;
import com.summit.runtime.tool.DefaultToolExecutionManager;
import com.summit.runtime.tool.DefaultToolInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReadSkillToolAutoConfigurationTest {
    @TempDir
    Path directory;

    @Test
    void bindsPropertiesAndRegistersDefaultTool() {
        try (AnnotationConfigApplicationContext context = context(Map.of(
                "lingxi.agent.runtime.tool.read-skill.max-output", 1234,
                "lingxi.agent.runtime.tool.read-skill.timeout", "3s"))) {
            context.refresh();
            ToolDefinition<?> definition = context.getBean("readSkillToolDefinition", ToolDefinition.class);
            assertEquals(ReadSkillTool.NAME, definition.name());
            assertEquals(1234, definition.maxOutput());
            assertEquals(3_000L, definition.timeout());
            assertEquals(ConcurrentPolicy.CONCURRENT, definition.concurrentPolicy());
            assertFalse(definition.hasSideEffects());
            assertTrue(definition.readOnly());
            assertFalse(definition.executor().requiresWorkspace());
        }
    }

    @Test
    void disablingToolRemovesItsDefinitionAndExecutor() {
        try (AnnotationConfigApplicationContext context = context(Map.of(
                "lingxi.agent.runtime.tool.read-skill.enabled", false))) {
            context.refresh();
            assertFalse(context.containsBean("readSkillToolDefinition"));
            assertTrue(context.getBeansOfType(ReadSkillTool.class).isEmpty());
        }
    }

    @Test
    void applicationDefinitionReplacesDefault() {
        try (AnnotationConfigApplicationContext context = context(Map.of())) {
            ToolDefinition<ToolExecutor> replacement = ToolDefinition.<ToolExecutor>builder()
                    .id(ReadSkillTool.NAME).name(ReadSkillTool.NAME)
                    .executor(call -> ToolExecuteResult.success("business resource"))
                    .maxOutput(999).timeout(1L).build();
            context.registerBean("readSkillToolDefinition", ToolDefinition.class, () -> replacement);
            context.refresh();
            assertSame(replacement, context.getBean("readSkillToolDefinition"));
            assertEquals(1, context.getBeansOfType(ToolDefinition.class).size());
        }
    }

    @Test
    void subsecondTimeoutRetainsItsExactDeadlineAndInvalidLimitsFail() {
        ReadSkillToolProperties properties = new ReadSkillToolProperties();
        properties.setTimeout(Duration.ofMillis(100));
        ReadSkillToolAutoConfiguration configuration = new ReadSkillToolAutoConfiguration();
        ReadSkillTool executor = new ReadSkillTool(new ObjectMapper());
        assertEquals(100L, configuration.readSkillToolDefinition(executor, properties).timeout());
        properties.setMaxOutput(0);
        assertThrows(IllegalArgumentException.class, () -> configuration.readSkillToolDefinition(executor, properties));
    }

    @Test
    void passesRootThroughRuntimeAndAppliesOutputLimitAndWhitelist() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Files.writeString(root.resolve("SKILL.md"), "long resource content ".repeat(100));
        ReadSkillToolProperties properties = new ReadSkillToolProperties();
        properties.setMaxOutput(80);
        ReadSkillTool tool = new ReadSkillTool(new ObjectMapper());
        ToolDefinition<ReadSkillTool> definition = new ReadSkillToolAutoConfiguration()
                .readSkillToolDefinition(tool, properties);
        ToolExecutionContext context = ToolExecutionContext.builder()
                .toolRegistry(new ToolRegistry(List.of(definition)))
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of())).build();
        try (DefaultToolExecutionManager manager = new DefaultToolExecutionManager(context,
                new DefaultLoopInterceptorProcessor(
                        List.of(new DefaultToolInterceptor(new DefaultTokenizer()))))) {
            ToolExecuteCommand command = command(root, List.of(ReadSkillTool.NAME));
            ToolExecuteResult result = manager.execute(command).getFirst();
            assertTrue(result.isSuccess(), result.getToolOutput());
            assertTrue(result.getToolOutput().contains("[OUTPUT_TRUNCATED]"), result.getToolOutput());
            assertTrue(result.getToolOutput().length() < 400, result.getToolOutput());
            assertTrue(manager.execute(command(root, List.of())).getFirst().isSuccess(),
                    "read_skill is a kernel tool: an empty whitelist must not take it away");
        }
    }

    @Test
    void autoConfigurationIsPublished() throws Exception {
        try (java.io.InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")) {
            assertNotNull(stream);
            assertTrue(new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                    .contains(ReadSkillToolAutoConfiguration.class.getName()));
        }
    }

    private AnnotationConfigApplicationContext context(Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.register(ReadSkillToolAutoConfiguration.class);
        return context;
    }

    private static ToolExecuteCommand command(Path root, List<String> allowed) {
        return ToolExecuteCommand.builder()
                .requests(List.of(new ToolCallRequest("call", ReadSkillTool.NAME, 0,
                        "{\"path\":\"SKILL.md\"}")))
                .executionId("test")
                .attributes(Map.of())
                .eventMetaData(Map.of())
                .toolSpec(ToolSpec.builder().toolList(allowed).build())
                .responseId("1234567890123456789")
                .skillConfig(new SkillConfig(List.of(root)))
                .build();
    }
}
