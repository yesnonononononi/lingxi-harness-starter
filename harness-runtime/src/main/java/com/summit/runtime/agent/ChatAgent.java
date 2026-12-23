package com.summit.runtime.agent;

import com.summit.core.agent.Agent;
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.conf.McpConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ReasoningEffortPlan;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.mcp.ScopeMcpProvider;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.runtime.ExecutionRuntime;
import com.summit.core.runtime.RuntimeFactory;
import com.summit.core.runtime.loop.ExecutionControl;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.workspace.BasicWorkspaceSpec;
import com.summit.core.workspace.WorkspaceOptions;
import com.summit.core.workspace.WorkspaceResolver;
import com.summit.core.workspace.WorkspaceSpec;
import com.summit.runtime.workspace.LocalWorkspaceProvider;
import lombok.AllArgsConstructor;
import lombok.experimental.SuperBuilder;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


/**
 * Base implementation for conversational agents.
 *
 * <p>Subclasses provide their identity and may override the protected resolution hooks while the
 * request/runtime/workspace lifecycle remains consistent.</p>
 */
@Slf4j
@AllArgsConstructor
@SuperBuilder
public abstract class ChatAgent implements Agent {
    protected final RuntimeFactory defaultRuntimeFactory;
    protected final ModelGateway modelGateway;
    protected final WorkspaceResolver workspaceResolver;
    private final ScopeMcpProvider scopeMcpProvider;
    private final ExecutionRepository executionRepository;
    private final ExecutionControl executionControl;
    private final SensitiveDataProvider<McpConfig> mcpConfigSensitiveDataProvider;
    private final SensitiveDataProvider<ModelConfig> modelConfigSensitiveDataProvider;

    /**
     * MCP scopes of the executions currently in flight, so a resumed execution reuses the scope its
     * suspension kept instead of opening a second set of connections.
     *
     * <p>Ownership contract: an entry is released only from a terminal state, so an execution that
     * is suspended and then abandoned keeps its scope. How long a suspension may last is a business
     * decision the framework does not model (see {@code docs/adr/loop-suspension-boundary.md}), so
     * there is deliberately no expiry here. A caller that gives up on a suspended execution must
     * cancel it so the state becomes terminal, and must resume it through {@link #execute(Execution)}
     * so the retained scope is reused and eventually released.</p>
     */
    private final Map<String, McpToolScope> mcpScopes = new ConcurrentHashMap<>();


    @Override
    public Execution createExecution(AgentRequest agentRequest) {
        Execution execution = Execution.create(agentRequest, id());

        executionRepository.save(execution);

        return execution;
    }

    @Override
    public Execution execute(AgentRequest agentRequest) {
        return this.execute(this.createExecution(agentRequest));
    }

    @Override
    public Execution execute(Execution execution) {
        if (execution == null) {
            throw new IllegalArgumentException("Execution must not be null");
        }
        if (execution.getExecutionState() != ExecutionState.CREATED && !execution.isSuspended()) {
            throw new IllegalStateException("Only a created or suspended execution can run: " + execution.getId());
        }
        try {
            ExecutionRuntime executionRuntime;
            try {
                executionRuntime = prepareExecutionRuntime(execution);
            } catch (RuntimeException e) {
                // Only fresh initialization belongs here; the loop owns its own outcome.
                if (execution.getExecutionState() == ExecutionState.CREATED) {
                    try {
                        executionControl.fail(execution, e).run();
                    } catch (RuntimeException saveFailure) {
                        if (saveFailure != e) e.addSuppressed(saveFailure);
                    }
                }
                throw e;
            }
            return executionRuntime.execute(execution);
        } finally {
            releaseIfTerminal(execution);
        }
    }

    private ExecutionRuntime prepareExecutionRuntime(Execution execution) {
        AgentRequest agentRequest = execution.getAgentRequest();

        Workspace workspace = resolveWorkspace(agentRequest);

        TextModelConfig config = invocationConfig(agentRequest);

        execution.setStreaming(config.isStream());

        McpToolScope mcpToolScope = openMcpScope(execution, workspace);

        return defaultRuntimeFactory.createRuntime(
                modelGateway.invoker(config, ModelChatCommand.class),
                workspace,
                mcpToolScope,
                config.visionSupported()
        );
    }

    /**
     * The configuration this invocation runs on: the request's thinking strength and retry ownership
     * applied onto the resolved model configuration.
     *
     * <p>The request's strength wins over the one its model configuration revision states, and the
     * effective value — preset or custom — is gated once here, before the conversation starts, so the
     * adapter never has to guess what to do with a strength it cannot send. Runtime retries own
     * control, attempt identity and budget, so a request that configured them switches the SDK's own
     * retries off: multiplying the two would turn one logical attempt into several wire calls nobody
     * can account for.</p>
     *
     * @throws IllegalArgumentException when the effective strength cannot be used with the resolved
     *                                  model and its output budget
     */
    protected TextModelConfig invocationConfig(AgentRequest agentRequest) {
        TextModelConfig config = resolveModelConfig(agentRequest);
        String effort = agentRequest.getReasoningEffort() != null
                ? agentRequest.getReasoningEffort() : config.getReasoningEffort();
        String refusal = ReasoningEffortPlan.invalidReason(config.getProtocol(), config.getModelName(), effort,
                config.getMaxTokens());
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        var builder = config.toBuilder().reasoningEffort(effort);
        if (agentRequest.getRetryConfig() != null && agentRequest.getRetryConfig().isEnabled()) {
            builder.maxRetries(0);
        }
        return builder.build();
    }

    /**
     * Resolves the model configuration for one request. The framework owns no model of its own:
     * a run always names the configuration it uses, so the rule has no precedence chain and no
     * fallback.
     *
     * @throws IllegalStateException when the request states no reference, no provider can resolve
     *                               one, or the referenced revision is unavailable
     */
    protected TextModelConfig resolveModelConfig(@NonNull AgentRequest agentRequest) {
        SensitiveDataSpec modelConfigSpec = agentRequest.getModelConfigSpec();
        if (modelConfigSpec == null) {
            throw new IllegalStateException(
                    "A request must reference its model configuration: modelConfigSpec is required");
        }
        if (modelConfigSensitiveDataProvider == null) {
            throw new IllegalStateException("A model configuration reference requires a SensitiveDataProvider<ModelConfig>");
        }
        ModelConfig requestConfig = modelConfigSensitiveDataProvider.get(modelConfigSpec.getId(), modelConfigSpec.getVersion());
        if (requestConfig == null) {
            throw new IllegalStateException("Model configuration revision is unavailable: id="
                    + modelConfigSpec.getId() + ", version=" + modelConfigSpec.getVersion());
        }
        return completeRequestConfig(requestConfig);
    }

    /**
     * Completes a request-level configuration that leaves connection facts to its owner.
     *
     * <p>The protocol is required here: it is the fact that selects an implementation, and a
     * configuration that does not state it cannot be completed without guessing from the model name.</p>
     * @return the configuration stated as the text capability this agent runs on
     * @throws IllegalStateException when the request states no reference, no provider can resolve
     *                               one, or the referenced revision is unavailable
     * @throws IllegalArgumentException when the referenced revision serves another capability
     */
    protected TextModelConfig completeRequestConfig(@NonNull ModelConfig requestConfig) {
        if (requestConfig.getProtocol() == null) {
            throw new IllegalArgumentException(
                    "A request-level model configuration must state its protocol: OPENAI or ANTHROPIC");
        }
        ensureNotBlank(requestConfig.getBaseUrl(), "baseUrl");
        ensureNotBlank(requestConfig.getApiKey(), "apiKey");
        ensureNotBlank(requestConfig.getModelName(), "modelName");
        return requestConfig.asText();
    }


    private static void ensureNotBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Value must be non-blank: " + name);
        }
    }

    /**
     * Resolves the workspace of one request without ever owning its lifetime.
     * A request without a spec uses the local process working directory ({@code user.dir}).
     *
     * <p>The resolver routes the spec to its provider on every call. Providers own any resource
     * reuse and cleanup; completing a request never destroys the returned workspace.</p>
     */
    protected Workspace resolveWorkspace(AgentRequest request) {
        WorkspaceOptions options = request.getWorkspaceOptions();
        WorkspaceSpec spec = request.getWorkspaceSpec();
        if (spec == null) {
            String workDir = options != null && options.getWorkDir() != null && !options.getWorkDir().isBlank()
                    ? options.getWorkDir() : System.getProperty("user.dir");
            spec = new BasicWorkspaceSpec(LocalWorkspaceProvider.TYPE, workDir);
        }
        return workspaceResolver.resolve(spec, options);
    }


    /**
     * Opens the MCP tool scope of this request, or reuses the one kept by a previous suspension of
     * the same execution. A request without MCP configuration gets the shared empty scope.
     *
     * <p>An explicit reference must resolve its exact revision; missing configuration must not
     * silently remove tools from a resumed execution.</p>
     */
    protected McpToolScope openMcpScope(Execution execution, Workspace workspace) {
        SensitiveDataSpec mcpConfigSpec = execution.getAgentRequest().getMcpConfigSpec();
        if (mcpConfigSpec == null) {
            return McpToolScope.EMPTY;
        }
        if (mcpConfigSensitiveDataProvider == null) {
            throw new IllegalStateException("An MCP configuration reference requires a SensitiveDataProvider<McpConfig>");
        }
        McpConfig mcpConfig = mcpConfigSensitiveDataProvider.get(mcpConfigSpec.getId(), mcpConfigSpec.getVersion());
        if (mcpConfig == null) {
            throw new IllegalStateException("MCP configuration revision is unavailable: id="
                    + mcpConfigSpec.getId() + ", version=" + mcpConfigSpec.getVersion());
        }
        if (mcpConfig.getMcp() == null || mcpConfig.getMcp().isEmpty()) {
            return McpToolScope.EMPTY;
        }
        if (scopeMcpProvider == null) {
            throw new IllegalStateException("Configured MCP servers require a ScopeMcpProvider");
        }
        return mcpScopes.computeIfAbsent(execution.getId(), ignored -> scopeMcpProvider.openScope(mcpConfig, workspace));
    }


    /**
     * Closes the MCP scope once the execution can no longer continue; a suspension keeps it.
     */
    private void releaseIfTerminal(Execution execution) {
        ExecutionState state = execution.getExecutionState();

        if (state != ExecutionState.COMPLETED && state != ExecutionState.CANCELLED
                && state != ExecutionState.FAILED) return;

        McpToolScope scope = mcpScopes.remove(execution.getId());
        if (scope != null) {
            scope.close();
        }
    }

}
