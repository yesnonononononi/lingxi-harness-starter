package com.summit.harness.springbootautoconfigure.config.tool;

import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolRegistry;
import com.summit.kernel.tools.gateway.CallToolExecutor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Registers the gateway every tool this run did not declare is called through.
 *
 * <p>Registering it as a framework built-in rather than leaving it to each consumer is what keeps
 * the model-facing tool list constant: the gateway is one more static declaration, so looking a
 * remote or an on-demand tool up never adds a function to the next round's request. It is an
 * ordinary static tool for the rest of the runtime — a run that does not want tools it never
 * declared need not name it, and being a kernel tool it is declared either way.</p>
 *
 * <p>Its {@code concurrentPolicy} is serial on purpose: the side effects of a tool reached this way
 * are unknown, and a batched gateway call would otherwise be admitted as read-only. A call that does
 * resolve is rewritten into the named tool's own call before concurrency is decided, so this policy
 * only covers the error path.</p>
 */
@AutoConfiguration
public class CallToolAutoConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "lingxi.agent.runtime.tool.call-tool",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    @ConditionalOnMissingBean(name = "callToolDefinition")
    public ToolDefinition<CallToolExecutor> callToolDefinition(ObjectProvider<ToolRegistry> toolRegistry) {
        String name = CallToolExecutor.NAME;
        return ToolDefinition.<CallToolExecutor>builder()
                // Resolved on every call rather than injected: the registry is built from the tool
                // definitions, this one included, so an eager reference would close a cycle.
                .executor(new CallToolExecutor(toolRegistry::getIfAvailable))
                .id(name)
                .name(name)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .description("""
                        Call a tool this run did not declare as a definition of its own: a remote (MCP) tool of a
                        connected server, or a local tool disclosed on demand. `search_tool` returns the exact name,
                        description and parameter schema of such a tool; pass that name as `name` and an object
                        matching its schema as `arguments`, e.g.
                        {"name": "the_name_search_tool_returned", "arguments": {}}. A tool declared in this run is
                        called directly and must never be passed here.
                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "name": {"type": "string", "description": "Exact name of the tool, as returned by search_tool."},
                            "arguments": {"type": "object", "additionalProperties": true, "description": "Arguments of that tool, matching its parameter schema. Omit when the tool takes none."}
                          },
                          "required": ["name"]
                        }
                        """)
                .maxOutput(4_000)
                // Only the error path is timed; a non-positive budget would be read as "no timeout".
                .timeout(1_000L)
                .build();
    }
}
