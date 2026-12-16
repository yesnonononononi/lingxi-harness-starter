package com.summit.kernel.tools.finish;

import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolResultType;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the {@code execution_finish} entry the model calls to end the loop.
 *
 * <p>A framework built-in: ending a run is a property of the loop, not a capability the application
 * hands the model, so the entry is declared and admitted under any allowlist and switched off only
 * through its own {@code lingxi.agent.runtime.tool.execution-finish.enabled} property. It is on
 * unless explicitly switched off, and {@code @ConditionalOnMissingBean} keeps it replaceable; a
 * replacement must keep {@link ExecutionFinishTool#NAME} and answer with a
 * {@link ToolResultType#FINISH} result, since that result type is what the loop acts on.
 */
@AutoConfiguration
@EnableConfigurationProperties(ExecutionFinishToolProperties.class)
public class ExecutionFinishToolAutoConfiguration {

    @Bean
    @ConditionalOnProperty(
            prefix = "lingxi.agent.runtime.tool.execution-finish",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    @ConditionalOnMissingBean(name = "executionFinishToolDefinition")
    public ToolDefinition<ExecutionFinishTool> executionFinishToolDefinition() {
        String name = ExecutionFinishTool.NAME;
        return ToolDefinition.<ExecutionFinishTool>builder()
                .executor(new ExecutionFinishTool())
                .id(name)
                .name(name)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .description("""
                        End the current execution. Call this tool with no arguments once the task is complete and
                        nothing remains to be done: the run stops after this round is recorded and no further
                        model round runs. Keep calling other tools while work is still pending.
                        """)
                .parametersJsonSchema("""
                        {
                          "type": "object",
                          "properties": {}
                        }
                        """)
                // The answer is one fixed sentence; the budget exists because every definition declares one.
                .maxOutput(1_000)
                .timeout(1_000L)
                .build();
    }
}
