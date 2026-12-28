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
                        Look up the tools callable in this run and return their names, descriptions and
                        parameter schemas. Tools this run does not declare — remote (MCP) tools of a connected
                        server and local tools disclosed on demand — are never declared as tools of their own:
                        search for one or more here to get their schemas, then call them through call_tool with
                        those exact names. Pass `keyword` for a single lookup or `keywords` (up to %d terms) to
                        batch-fetch multiple tools in one call; hits are deduplicated and ranked by name
                        relevance. Pass `scope` as an array to search only part of the sources: `"local"` for
                        this run's own tools, `"mcp:<serverName>"` for one connected server, several entries
                        to search them together. Omitting keyword, keywords and scope lists every callable
                        tool; each hit carries `gateway` when it must be called through that entry, and omits
                        it when the tool is declared and callable directly.
                        """.formatted(SearchToolExecutor.MAX_KEYWORDS))
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "keyword": {"type": "string", "description": "Single fuzzy keyword matched against tool name and description. Optional; omit both keyword and keywords to list all callable tools in scope."},
                            "keywords": {
                              "type": "array",
                              "items": {"type": "string"},
                              "maxItems": %d,
                              "description": "Batch of up to %d fuzzy keywords to look up multiple tools in one call. Results are merged, deduplicated, and ranked by name relevance."
                            },
                            "scope": {
                              "type": "array",
                              "items": {"type": "string"},
                              "description": "Sources to search instead of every one: `local` for this run's own tools, including the ones disclosed on demand, or `mcp:<serverName>` for one connected MCP server. Several entries search their union. An entry naming no such source returns no hits together with the names that exist in `servers`."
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
