package com.summit.harness.springbootautoconfigure.config.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolRegistry;
import com.summit.harness.springbootautoconfigure.properties.tool.SearchToolProperties;
import com.summit.kernel.tools.search.SearchToolExecutor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the tool-lookup entry.
 *
 * <p>A framework built-in rather than an application tool: the entry is what makes remote tools
 * reachable at all, so leaving its registration to each consumer is how a request ends up with MCP
 * servers connected and no way to call them. It is on unless explicitly switched off, and
 * {@code @ConditionalOnMissingBean} keeps it replaceable — an application that wants a different
 * lookup policy declares its own {@code searchToolDefinition} and this one backs off. That
 * implementation must keep {@link SearchToolExecutor#NAME} as its tool name, since the model's
 * prompt refers to it by that name. It authorizes nothing beyond itself: calling a tool it hands
 * out is {@code call_tool}, an entry of its own.</p>
 *
 * <p>Deliberately no ordering against the registry: the definition is collected through
 * {@code ObjectProvider} at call time, so it does not matter whether the registry is built before or
 * after this bean.</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(SearchToolProperties.class)
public class SearchToolAutoConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "lingxi.agent.runtime.tool.search-tool",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    @ConditionalOnMissingBean(name = "searchToolDefinition")
    public ToolDefinition<SearchToolExecutor> searchToolDefinition(ObjectMapper objectMapper,
                                                                   ObjectProvider<ToolRegistry> toolRegistry,
                                                                   SearchToolProperties properties) {
        String name = SearchToolExecutor.NAME;
        return ToolDefinition.<SearchToolExecutor>builder()
                // Resolved on every call rather than injected: the registry is built from the tool
                // definitions, this one included, so an eager reference would close a cycle.
                .executor(new SearchToolExecutor(objectMapper, toolRegistry::getIfAvailable,
                        properties.getMaxMatches()))
                .id(name)
                .name(name)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .description("""
                        Look up the tools callable in this run: names, descriptions and parameter schemas. A tool
                        this run never declared — a remote (MCP) tool or a local tool disclosed on demand — is
                        reachable only this way: find it here, then call it through call_tool with that exact
                        name. Omitting keyword, keywords and scope lists every callable tool; a hit carries
                        `gateway` when it must be called through that entry.
                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "keyword": {"type": "string", "description": "One fuzzy keyword matched against tool name and description."},
                            "keywords": {
                              "type": "array",
                              "items": {"type": "string"},
                              "maxItems": %d,
                              "description": "Up to %d fuzzy keywords looked up in one call; merged, deduplicated, ranked by name relevance."
                            },
                            "scope": {
                              "type": "array",
                              "items": {"type": "string"},
                              "description": "Sources to search: `local` (this run's own tools, including the ones disclosed on demand), `mcp:<serverName>` for one connected server, or several entries (their union). An unknown source returns no hits plus the names that exist in `servers`."
                            }
                          }
                        }
                        """.formatted(SearchToolExecutor.MAX_KEYWORDS, SearchToolExecutor.MAX_KEYWORDS))
                // A non-positive budget would truncate every response or disable bounding.
                .maxOutput(Math.max(properties.getMaxOutput(), 1))
                // A non-positive budget would be read as "no timeout" by the tool runtime.
                .timeout(Math.max(properties.getTimeout().toMillis(), 1L))
                .build();
    }
}
