package com.summit.harness.springbootautoconfigure.config.agent;

import com.summit.core.conf.McpConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.mcp.ScopeMcpProvider;
import com.summit.core.model.ModelGateway;
import com.summit.core.runtime.RuntimeFactory;
import com.summit.core.runtime.loop.ExecutionControl;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.runtime.loop.Lifecycle.RuntimeLifecycleManager;
import com.summit.core.transaction.RuntimeTransactionalSupport;
import com.summit.core.workspace.WorkspaceResolver;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentLoopProperties;
import com.summit.harness.springbootautoconfigure.properties.agent.AgentToolFailureProperties;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.agent.ChatAgent;
import com.summit.runtime.agent.DefaultChatAgent;
import com.summit.runtime.loop.DefaultExecutionController;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@EnableConfigurationProperties({AgentLoopProperties.class, AgentToolFailureProperties.class})
public class AgentConfiguration {
    @Bean
    @ConditionalOnMissingBean(ChatAgent.class)
    public ChatAgent defaultChatAgent(
            RuntimeFactory defaultRuntimeFactory,
            ModelGateway modelGateway,
            WorkspaceResolver workspaceResolver,
            ScopeMcpProvider scopeMcpProvider,
            ExecutionRepository executionRepository,
            ExecutionControl executionControl,
            ObjectProvider<SensitiveDataProvider<McpConfig>> mcpConfigSensitiveDataProvider,
            ObjectProvider<SensitiveDataProvider<ModelConfig>> modelConfigSensitiveDataProvider
    ) {
        return DefaultChatAgent.builder()
                .defaultRuntimeFactory(defaultRuntimeFactory)
                .executionControl(executionControl)
                .workspaceResolver(workspaceResolver)
                .executionRepository(executionRepository)
                .mcpConfigSensitiveDataProvider(mcpConfigSensitiveDataProvider.getIfAvailable())
                .modelConfigSensitiveDataProvider(modelConfigSensitiveDataProvider.getIfAvailable())
                .scopeMcpProvider(scopeMcpProvider)
                .modelGateway(modelGateway)
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(ExecutionControl.class)
    public ExecutionControl executionControl(ObjectProvider<ChatAgent> agent,
                                             ExecutionRepository executionRepository,
                                             RuntimeEventPublisher runtimeEvents,
                                             RuntimeLifecycleManager runtimeLifecycleManager,
                                             ObjectProvider<RuntimeTransactionalSupport> transactionalSupport) {
        return new DefaultExecutionController(agent::getObject, executionRepository, runtimeEvents,
                runtimeLifecycleManager, transactionalSupport.getIfAvailable(RuntimeTransactionalSupport::direct));
    }

    /**
     * The loop budgets that stay fixed for the whole process.
     *
     * <p>Two budgets are deliberately not here: the context window is stated by each request on
     * {@code AgentRequest.contextSpec} and re-read at every checkpoint, and the model-round budget
     * is stated by {@code AgentRequest.maxSteps} and copied into the execution when it is created.
     * The compaction thresholds the kernel-tools module used to publish are gone with the window.</p>
     */
    @Bean
    @ConditionalOnMissingBean(AgentConfig.class)
    public AgentConfig agentConfig(AgentLoopProperties loopProperties,
                                   AgentToolFailureProperties toolFailure) {
        return AgentConfig.builder()
                .maxConsecutiveCompactions(loopProperties.getMaxConsecutiveCompactions())
                .toolFailurePolicy(toolFailure == null ? null : toolFailure.toPolicy())
                .build();
    }
}
