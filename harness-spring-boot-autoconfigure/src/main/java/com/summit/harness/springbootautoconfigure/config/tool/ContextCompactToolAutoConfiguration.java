package com.summit.harness.springbootautoconfigure.config.tool;

import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolDefinition;
import com.summit.harness.springbootautoconfigure.properties.tool.ContextCompactToolProperties;
import com.summit.runtime.compact.DefaultModelCompacter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the context-compaction tool.
 *
 * <p>A framework built-in: compaction is a property of running a loop against a finite context, not
 * a capability the application decides to hand the model. It is on unless explicitly switched off,
 * and {@code @ConditionalOnMissingBean} keeps it replaceable.</p>
 *
 * <p>The compaction thresholds are not published here: the window that starts compaction — input
 * budget, trigger ratio and summarize attempts — is stated by each request on
 * {@code AgentRequest.contextSpec} and read by the checkpoint at every round, so there is no
 * process-wide value for this module to own.</p>
 */
@AutoConfiguration
@EnableConfigurationProperties(ContextCompactToolProperties.class)
public class ContextCompactToolAutoConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "lingxi.agent.runtime.tool.context-compact",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    @ConditionalOnMissingBean(name = "contextCompactToolDefinition")
    public ToolDefinition<DefaultModelCompacter> contextCompactToolDefinition(DefaultModelCompacter compacter) {
        String name = KernelTools.COMPACT_CONTEXT;
        return ToolDefinition.<DefaultModelCompacter>builder()
                .executor(compacter)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .id(name)
                .name(name)
                .description("""
                        Context compression tool. Call this tool when the conversation has accumulated too much content and you need to summarize the history to free up context.
                        The 'context' parameter is required and must contain the full conversation history (as a JSON string of messages) that needs to be compressed.

                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {
                            "context": {"type": "string", "description": "The full conversation history to compress, as a JSON string. Required parameter."}
                          },
                          "required": ["context"]
                        }
                        """)
                .maxOutput(500)
                .timeout(30_000L)
                .build();
    }
}
