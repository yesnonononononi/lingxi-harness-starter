package com.summit.kernel.tools.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内核工具的配置真的落到行为上。
 *
 * <p>「支持 yaml 配置」只有在配置被读进去、并且改变了可观察行为时才算数。这里直接驱动装配方法，
 * 不需要启动 Spring：属性对象 → {@code ToolDefinition} → 实际执行一次检索，全程可断言。</p>
 */
class SearchToolAutoConfigurationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("max-matches 决定单次检索返回条数")
    void maxMatchesReachesTheExecutor() throws Exception {
        SearchToolProperties properties = new SearchToolProperties();
        properties.setMaxMatches(2);

        ToolDefinition<SearchToolExecutor> definition = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(5)), properties);

        JsonNode body = objectMapper.readTree(
                definition.executor().execute(execution("")).getToolOutput());

        assertEquals(5, body.get("total").asInt(), "total 仍是真实全量");
        assertEquals(2, body.get("returned").asInt(), "返回条数取自配置");
        assertEquals(2, body.get("tools").size());
    }

    @Test
    @DisplayName("timeout 决定工具的超时毫秒数")
    void timeoutReachesTheDefinition() {
        SearchToolProperties properties = new SearchToolProperties();
        properties.setTimeout(Duration.ofSeconds(3));

        ToolDefinition<SearchToolExecutor> definition = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(1)), properties);

        assertEquals(3_000L, definition.timeout());
    }

    @Test
    @DisplayName("亚秒超时保留原值，而不是被凑整成 1 秒")
    void subSecondTimeoutRetainsItsOwnValue() {
        SearchToolProperties properties = new SearchToolProperties();
        properties.setTimeout(Duration.ofMillis(200));

        ToolDefinition<SearchToolExecutor> definition = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(1)), properties);

        assertEquals(200L, definition.timeout());
    }

    @Test
    @DisplayName("max-output 决定工具输出字符预算，非正值收敛到 1")
    void maxOutputReachesTheDefinition() {
        SearchToolProperties properties = new SearchToolProperties();
        properties.setMaxOutput(20_000);

        ToolDefinition<SearchToolExecutor> definition = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(1)), properties);

        assertEquals(20_000, definition.maxOutput());

        properties.setMaxOutput(0);
        ToolDefinition<SearchToolExecutor> clamped = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(1)), properties);

        assertEquals(1, clamped.maxOutput());
    }

    @Test
    @DisplayName("默认值：15 条 / 12000 字符 / 10 秒，且 schema 暴露 keyword、keywords 与 scope")
    void defaultsMatchThePropertyFieldDefaults() throws Exception {
        SearchToolProperties properties = new SearchToolProperties();

        ToolDefinition<SearchToolExecutor> definition = new SearchToolAutoConfiguration()
                .searchToolDefinition(objectMapper, provider(registryOf(40)), properties);

        assertEquals(15, properties.getMaxMatches());
        assertEquals(12_000, properties.getMaxOutput());
        assertEquals(12_000, definition.maxOutput());
        assertEquals(10_000L, definition.timeout());
        assertEquals(ConcurrentPolicy.CONCURRENT, definition.concurrentPolicy());
        assertFalse(definition.hasSideEffects());
        assertTrue(definition.readOnly());
        assertEquals(SearchToolExecutor.NAME, definition.name());

        JsonNode schema = objectMapper.readTree(definition.parametersJsonSchema());
        JsonNode props = schema.get("properties");
        assertEquals("string", props.get("keyword").get("type").asText());
        assertEquals("array", props.get("keywords").get("type").asText());
        assertEquals(SearchToolExecutor.MAX_KEYWORDS, props.get("keywords").get("maxItems").asInt());
        assertEquals("array", props.get("scope").get("type").asText(),
                "scope 只声明成字符串列表：服务名是动态的，写进 enum 会每轮换前缀");
        assertEquals("string", props.get("scope").get("items").get("type").asText());
    }

    // --- helpers ---------------------------------------------------------------------------

    private static ToolRegistry registryOf(int count) {
        List<ToolDefinition<?>> tools = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String name = "tool_" + i;
            tools.add(ToolDefinition.builder()
                    .id(name).name(name).maxOutput(100).timeout(5L)
                    .description("static " + name)
                    .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                    .hasSideEffects(false)
                    .executor(execution -> ToolExecuteResult.success("ok"))
                    .build());
        }
        ToolRegistry registry = new ToolRegistry(List.of());
        registry.register(tools);
        return registry;
    }

    private static ObjectProvider<ToolRegistry> provider(ToolRegistry registry) {
        return new ObjectProvider<>() {
            @Override
            public ToolRegistry getObject() {
                return registry;
            }

            @Override
            public ToolRegistry getObject(Object... args) {
                return registry;
            }

            @Override
            public ToolRegistry getIfAvailable() {
                return registry;
            }

            @Override
            public ToolRegistry getIfUnique() {
                return registry;
            }
        };
    }

    private static ToolExecution execution(String args) {
        return ToolExecution.builder()
                .executionId("execution-1")
                .args(args)
                .accessScope(ToolAccessScope.UNRESTRICTED)
                .build();
    }
}
