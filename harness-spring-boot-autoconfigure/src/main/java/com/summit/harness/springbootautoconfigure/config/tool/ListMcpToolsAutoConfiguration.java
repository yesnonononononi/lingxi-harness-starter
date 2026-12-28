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
                        List the tools a connected MCP server contributed to this run, by name and description.
                        The system prompt shows one line per MCP server with how many tools it has; call this with
                        that server's name to see which tools they are. A server with more tools than one window can
                        hold is listed in successive windows: pass start and end to read a later one, and keep calling
                        while the result's hasMore is true. Returns no parameter schema: use search_tool for
                        the schema of a tool you have picked, then call_tool to call it. Omitting the name
                        lists the tools of every connected server.
                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "mcpName": {"type": "string", "description": "Name of the MCP server to list, as shown in the system prompt's MCP section. Optional; omit to list every connected server."},
                            "start": {"type": "integer", "minimum": 0, "description": "First tool index to read, zero-based, in name order. Optional; defaults to 0. Use it to read past the first window."},
                            "end": {"type": "integer", "minimum": 0, "description": "Index one past the last tool to read; the range [start, end) is returned. Optional; defaults to start plus the default window size. A range wider than the cap is narrowed to it."}
                          }
                        }
                        """)
                .maxOutput(4_000)
                // A non-positive budget would be read as "no timeout", so one millisecond is the floor.
                .timeout(Math.max(properties.getTimeout().toMillis(), 1L))
                .build();
    }
}
