package com.summit.runtime.conversation;

import com.summit.core.agent.Execution;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.api.ResponseIdGenerator;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.ModelInvoker;
import com.summit.core.runtime.ExecutionRuntime;
import com.summit.core.runtime.RuntimeFactory;
import com.summit.core.runtime.loop.*;
import com.summit.core.runtime.loop.lifestyle.RuntimeLifeStyleManager;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.ToolExecutionManager;
import com.summit.core.transaction.RuntimeTransactionalSupport;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.compact.DefaultContextPruner;
import com.summit.runtime.compact.DefaultModelCompacter;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.loop.BoundaryChecker;
import com.summit.runtime.loop.RuntimeProcessorTemplate;
import lombok.Builder;
import lombok.RequiredArgsConstructor;

import java.util.List;

@Builder
@RequiredArgsConstructor
public class DefaultRuntimeFactory implements RuntimeFactory {
    private final RuntimeEventPublisher runtimeEventPublisher;
    private final AgentEventPublisher agentEventPublisher;
    private final ResponseIdGenerator responseIdGenerator;
    private final ToolExecutionManager toolExecutionManager;
    private final ConversationManager conversationManager;
    private final CompactSummaryApplier compactSummaryApplier;
    private final Tokenizer tokenizer;
    private final com.summit.core.runtime.loop.ContextUsageReporter usage;
    private final AgentConfig agentConfig;
    private final RuntimeLifeStyleManager runtimeLifeStyleManager;
    private final List<ExecutionFailureObserver> failureObservers;
    private final ExecutionRepository executionRepository;
    private final ExecutionControl executionControl;
    private final LoopInterceptorProcessor loopInterceptorProcessor;
    private final RuntimeTransactionalSupport transactionalSupport;
    /** Local history pruning (prune band). */
    private final DefaultContextPruner contextPruner;
    /** Model deep compaction (summarize band). */
    private final DefaultModelCompacter modelCompacter;
    /**
     * The per-execution boundary checker (budget limits, compaction bands, token exhaustion).
     *
     * <p>Injected rather than constructed here so the decision policy is replaceable: the checker is
     * stateless — every bit of per-run state lives on the {@link Execution} passed to it — so one
     * shared instance serves all executions. Left nullable and defaulted below for direct builder use
     * outside Spring.</p>
     */
    private final RuntimeBoundaryChecker boundaryChecker;

    @Override
    public ExecutionRuntime createRuntime(ModelInvoker<ModelChatCommand, ChatResponseEntity> modelInvoker,
                                         Workspace workspace, McpToolScope mcpToolScope) {
        return createRuntime(modelInvoker, workspace, mcpToolScope, null);
    }

    @Override
    public ExecutionRuntime createRuntime(ModelInvoker<ModelChatCommand, ChatResponseEntity> modelInvoker,
                                         Workspace workspace, McpToolScope mcpToolScope,
                                         Boolean supportsVision) {
        return new RuntimeProcessorTemplate(
                RuntimeContext.builder()
                        .workspace(workspace)
                        .invoker(modelInvoker)
                        .runtimeEventPublisher(runtimeEventPublisher)
                        .agentEventPublisher(agentEventPublisher)
                        .responseIdGenerator(responseIdGenerator)
                        .toolExecutionManager(toolExecutionManager)
                        .conversationManager(conversationManager)
                        .compactSummaryApplier(compactSummaryApplier)
                        .runtimeLifeStyleManager(runtimeLifeStyleManager)
                        .failureObservers(failureObservers)
                        .usage(usage)
                        .runtimeTransactionalSupport(transactionalSupport)
                        .tokenizer(tokenizer)
                        .loopInterceptorProcessor(loopInterceptorProcessor)
                        .executionRepository(executionRepository)
                        .executionControl(executionControl)
                        .mcpToolScope(mcpToolScope)
                        .maxConsecutiveCompactions(agentConfig.maxConsecutiveCompactions())
                        .toolFailurePolicy(agentConfig.toolFailurePolicy())
                        .imageWindow(agentConfig.imageWindow())
                        .modelSupportsVision(supportsVision)
                        .runtimeBoundaryChecker(boundaryCheckerOrDefault())
                        .build()
        );
    }

    /** The configured checker, or a freshly built default one when the caller wired none. */
    private RuntimeBoundaryChecker boundaryCheckerOrDefault() {
        if (boundaryChecker != null) {
            return boundaryChecker;
        }
        return new BoundaryChecker(agentConfig, tokenizer, conversationManager,
                contextPruner, modelCompacter, usage,
                toolExecutionManager == null ? null : toolExecutionManager.toolRegistry());
    }
}
