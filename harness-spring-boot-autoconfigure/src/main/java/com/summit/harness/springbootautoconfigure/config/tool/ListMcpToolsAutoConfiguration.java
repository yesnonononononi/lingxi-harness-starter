package com.summit.harness.springbootautoconfigure.config.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.harness.springbootautoconfigure.properties.tool.ListMcpToolsProperties;
import com.summit.kernel.tools.mcp.ListMcpToolsExecutor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the {@code list_mcp_tools} entry.
 *
 * <p>{@code @ConditionalOnMissingBean} keeps it replaceable; a replacement must keep
 * {@link ListMcpToolsExecutor#NAME}, since the assembled prompt refers to the tool by that name.
 */
@AutoConfiguration
@EnableConfigurationProperties(ListMcpToolsProperties.class)
public class ListMcpToolsAutoConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "lingxi.agent.runtime.tool.list-mcp-tools",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    @ConditionalOnMissingBean(name = "listMcpToolsDefinition")
    public ToolDefinition<ListMcpToolsExecutor> listMcpToolsDefinition(ObjectMapper objectMapper,
                                                                       ListMcpToolsProperties properties) {
        String name = ListMcpToolsExecutor.NAME;
        return ToolDefinition.<ListMcpToolsExecutor>builder()
                .executor(new ListMcpToolsExecutor(objectMapper, properties.getMaxWindow(), properties.getDefaultWindow()))
                .id(name)
                .name(name)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .description("""
                        List the tools a connected MCP server contributed to this run, by name and description. A
                        server with more tools than one window can hold is listed in successive windows: pass
                        start and end and keep calling while the result's hasMore is true. No parameter schemas
                        here: use search_tool for a picked tool's schema, then call_tool to call it.
                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "mcpName": {"type": "string", "description": "MCP server to list, as named in the system prompt's MCP section. Omit to list every connected server."},
                            "start": {"type": "integer", "minimum": 0, "description": "First tool index to read, zero-based, in name order. Defaults to 0."},
                            "end": {"type": "integer", "minimum": 0, "description": "Index one past the last tool to read: [start, end). Defaults to start plus the window size; a wider range is narrowed to the cap."}
                          }
                        }
                        """)
                .maxOutput(4_000)
                // A non-positive budget would be read as "no timeout", so one millisecond is the floor.
                .timeout(Math.max(properties.getTimeout().toMillis(), 1L))
                .build();
    }
}
