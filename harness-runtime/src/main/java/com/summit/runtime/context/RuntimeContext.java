package com.summit.runtime.context;


import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.CheckpointSaver;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseIdGenerator;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.ModelInvoker;
import com.summit.core.runtime.loop.*;
import com.summit.core.runtime.loop.lifestyle.RuntimeLifeStyleManager;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.ToolExecutionManager;
import com.summit.core.transaction.RuntimeTransactionalSupport;
import com.summit.runtime.conversation.SnowflakeResponseIdGenerator;
import com.summit.runtime.compact.DefaultCompactSummaryApplier;
import com.summit.runtime.agent.AgentConfig;
import lombok.Getter;
import lombok.experimental.SuperBuilder;

import java.util.List;

/**
 * Everything one loop run needs, gathered by the runtime and handed to the loop.
 *
 * <p>An assembly object, not a domain type: it holds no execution state and no invariant, and it
 * lives in the runtime because only the runtime decides how a run is wired. The callback surface
 * applications program against is {@link com.summit.core.runtime.loop.LoopContext}.</p>
 */
@Getter
@SuperBuilder
public class RuntimeContext {
    /** Shared empty surface: a run without renderers publishes into nothing, never into a null. */
    private static final AgentEventPublisher EMPTY_AGENT_EVENTS = new AgentEventPublisher(List.of());

    private final RuntimeLifeStyleManager runtimeLifeStyleManager;
    private final List<ExecutionFailureObserver> failureObservers;
    private final RuntimeBoundaryChecker runtimeBoundaryChecker;
    private final CompactSummaryApplier compactSummaryApplier;
    private final ExecutionRepository executionRepository;
    private final ExecutionControl executionControl;
    private final ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker;
    private final LoopInterceptorProcessor loopInterceptorProcessor;
    private final Workspace workspace;
    private final ConversationManager conversationManager;
    private final RuntimeEventPublisher runtimeEventPublisher;
    private final AgentEventPublisher agentEventPublisher;
    private final ResponseIdGenerator responseIdGenerator;
    private final ToolExecutionManager toolExecutionManager;
    private final ContextUsageReporter usage;
    private final Tokenizer tokenizer;
    private final RuntimeTransactionalSupport runtimeTransactionalSupport;

    /**
     * MCP tools declared by this request. Request-scoped by construction and closed by the runtime
     * when the execution reaches a terminal state.
     */
    private final McpToolScope mcpToolScope;
    /**
     * Consecutive compaction rounds this run tolerates before the loop gives up, or {@code null} to
     * use the runtime's default.
     *
     * <p>Carried on the context rather than read from a constant inside the loop, so the budget is a
     * configuration decision like every other one. Left nullable because this context is also built
     * directly outside Spring, where the caller may have no opinion.</p>
     */
    private final Integer maxConsecutiveCompactions;

    /**
     * Tool failure budgets of this run.
     *
     * <p>Same rule as {@link #maxConsecutiveCompactions}: a configuration decision carried on the
     * context instead of a constant inside the loop, nullable for contexts built outside Spring.</p>
     */
    private final AgentConfig.ToolFailurePolicy toolFailurePolicy;

    /**
     * Inline image budget of this run.
     *
     * <p>Same rule as the budgets above: the trimming policy is a configuration decision, so the loop
     * receives it instead of reading a constant. {@code null} means the caller wired none and the
     * defaults apply.</p>
     */
    private final AgentConfig.ImageWindow imageWindow;

    /**
     * Whether the model of this run accepts image input; {@code null} means unstated.
     *
     * <p>Carried here because only the layer that resolved the model configuration knows it, and the
     * loop must not inject images a model cannot read.</p>
     */
    private final Boolean modelSupportsVision;




    /**
     * Direct builder users get a pass-through: nothing to join, nothing to roll back.
     *
     * <p>The runtime closes every run through this hook, so it must never be {@code null} — a
     * context assembled outside Spring would otherwise fail at the one moment it cannot recover:
     * the finalize step, after the loop's work is already done.</p>
     */
    public RuntimeTransactionalSupport getRuntimeTransactionalSupport() {
        return runtimeTransactionalSupport == null ? RuntimeTransactionalSupport.direct() : runtimeTransactionalSupport;
    }

    /** The MCP tools of this request, never {@code null}. */
    public McpToolScope getMcpToolScope() {
        return mcpToolScope == null ? McpToolScope.EMPTY : mcpToolScope;
    }

    public List<ExecutionFailureObserver> getFailureObservers() {
        return failureObservers == null ? List.of() : failureObservers;
    }

    /** Tool failure budgets, never {@code null}: an unconfigured context uses the runtime defaults. */
    public AgentConfig.ToolFailurePolicy getToolFailurePolicy() {
        return toolFailurePolicy == null ? AgentConfig.ToolFailurePolicy.DEFAULT : toolFailurePolicy;
    }

    /** The inline image budget of this run, never {@code null}. */
    public AgentConfig.ImageWindow getImageWindow() {
        return imageWindow == null ? new AgentConfig.ImageWindow(null, null) : imageWindow;
    }

    /**
     * Whether this run's model accepts image input, never ambiguous.
     *
     * <p>Unstated reads as supported: rejecting images on a guess would silently drop the one thing the
     * model was asked to look at. The rule itself lives in {@link ModelConfig#visionSupported(Boolean)},
     * so this end and the layer that resolved the configuration cannot drift apart.</p>
     */
    public boolean modelVisionSupported() {
        return ModelConfig.visionSupported(modelSupportsVision);
    }

    /** Direct builder users share one generator so separate runtimes do not reuse worker sequences. */
    public ResponseIdGenerator getResponseIdGenerator() {
        return responseIdGenerator == null ? SnowflakeResponseIdGenerator.DEFAULT : responseIdGenerator;
    }

    /** Direct builder users retain the default summary application behavior. */
    public CompactSummaryApplier getCompactSummaryApplier() {
        if (compactSummaryApplier != null) return compactSummaryApplier;
        // The rebuild publishes a fact, so it needs a checkpoint behind that fact. Persistence is the
        // runtime's, and this context holds the repository: hand its save action over rather than the
        // repository, so the applier can stay ignorant of where sessions are stored.
        return new DefaultCompactSummaryApplier(conversationManager,
                executionRepository == null ? CheckpointSaver.NONE : executionRepository::save);
    }

    /**
     * The streaming surface, never {@code null}.
     *
     * <p>Same convention as the other collaborators here: a context assembled outside Spring has no
     * renderer to notify, and "nobody is listening" must not turn into an NPE on the run's own
     * notification path. The context surface is deliberately absent: those facts belong to the
     * {@link ConversationManager} that produced them and are published by it.</p>
     */
    public AgentEventPublisher getAgentEventPublisher() {
        return agentEventPublisher == null ? EMPTY_AGENT_EVENTS : agentEventPublisher;
    }

}
