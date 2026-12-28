package com.summit.runtime.model;

import com.summit.core.agent.Execution;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.event.InvokeRetryEvent;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.runtime.util.RetryUtil;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolVisibility;
import com.summit.runtime.context.RuntimeContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Assembles the {@link ModelChatCommand} of one loop round: the conversation so far, the tools the model may see under the current whitelist, and — for streaming executions — the handler that turns model deltas into runtime events.
 */
@Slf4j
@RequiredArgsConstructor
public class ModelRequestFactory {

    private final RuntimeContext context;

    /**
     * @param control cooperative control signal of the running execution, wired into the streaming
     *                handler so a suspend or cancel request interrupts the model call in flight.
     *                May be {@code null} for non-streaming or detached invocations.
     */
    public ModelChatCommand build(Execution execution,
                                  List<String> allowedTools,
                                  String responseId,
                                  ExecutionControlSignal control
    ) {
        return createCommand(new CommandInputs(execution, responseId, control,
                snapshotRequest(execution, allowedTools), execution.getAgentRequest().getRetryConfig(), null));
    }

    /**
     * Retries share this round's input collections; only attempt identity and streaming state change.
     */
    public Supplier<ModelChatCommand> buildAttempts(Execution execution, List<String> allowedTools,
                                                    ExecutionControlSignal control, ModelInvocationUsage invocationUsage) {
        Objects.requireNonNull(invocationUsage, "invocationUsage");
        ChatRequestEntity snapshot = snapshotRequest(execution, allowedTools);
        ModelRetryConfig retryConfig = execution.getAgentRequest().getRetryConfig();
        return () -> createCommand(new CommandInputs(execution,
                execution.nextResponseId(context.getResponseIdGenerator()), control, snapshot, retryConfig,
                invocationUsage));
    }

    private ChatRequestEntity snapshotRequest(Execution execution, List<String> allowedTools) {
        return ChatRequestEntity.builder()
                .modalityOptions(execution.getAgentRequest().getModalityOptions())
                .headers(execution.getAgentRequest().requestHeadersOrEmpty())
                .messages(List.copyOf(context.getConversationManager().messages(execution)))
                .tools(availableTools(allowedTools)).build();
    }

    /** Everything one model round needs to build its command. */
    private record CommandInputs(Execution execution, String responseId, ExecutionControlSignal control,
                                 ChatRequestEntity snapshot, ModelRetryConfig retryConfig,
                                 ModelInvocationUsage invocationUsage) {
    }

    private ModelChatCommand createCommand(CommandInputs inputs) {
        Execution execution = inputs.execution();
        String responseId = inputs.responseId();
        ExecutionControlSignal control = inputs.control();
        ChatRequestEntity snapshot = inputs.snapshot();
        ModelRetryConfig retryConfig = inputs.retryConfig();
        ModelInvocationUsage invocationUsage = inputs.invocationUsage();
        ModelChatCommand.ModelChatCommandBuilder builder = ModelChatCommand.builder()
                .executionId(execution.getId())
                .responseId(responseId)
                .signal(control)
                .eventMetaData(execution.eventMetaData())
                .requestHeaders(snapshot.headersOrEmpty())
                .beforeAttempt(() -> {
                    context.getRuntimeBoundaryChecker().checkModelAttempt(execution);
                    if (control != null) control.checkInterruption();
                    execution.incrementModelAttempts();
                })
                .chatRequest(ChatRequestEntity.builder()
                        .modalityOptions(snapshot.getModalityOptions())
                        .headers(snapshot.headersOrEmpty())
                        .messages(snapshot.getMessages())
                        .tools(snapshot.getTools())
                        .build())
                .retryConfig(retryConfig)
                .invocationUsage(invocationUsage)
                .runtimeEventPublisher(context.getRuntimeEventPublisher())
                .agentEventPublisher(context.getAgentEventPublisher())
                .streaming(execution.isStreaming());
        if (execution.isStreaming()) {
            builder.streamingChatResponseHandler(streamingHandler(execution, control, responseId, invocationUsage));
        }
        return builder.build();
    }

    /**
     * The invoker supplies the task; request configuration can only select retry settings.
     *
     * @param command        the attempt whose settings and events are bound to the policy
     * @param task           supplier of the task to run; consulted once per attempt so a retry can
     *                       run in its own transaction boundary or with a brand new command object
     * @param currentAttempt supplier of the attempt currently in flight, used for retry events
     */
    public static <R> RetryUtil.RetryConf<R> buildRetryConfig(ModelCommand command,
                                                              Supplier<RetryUtil.Task<R>> task,
                                                              Supplier<? extends ModelCommand> currentAttempt
    ) {
        ModelRetryConfig settings = Objects.requireNonNull(command.retryConfig(), "retryConfig");
        Duration initialDelay = Objects.requireNonNull(settings.getInitialDelay(), "initialDelay");
        Duration maxDelay = Objects.requireNonNull(settings.getMaxDelay(), "maxDelay");
        if (initialDelay.isNegative() || maxDelay.isNegative() || settings.getMaxRetries() < 0 || settings.getMultiplier() < 1) {
            throw new IllegalArgumentException("Retry delays and count must be non-negative; multiplier must be positive");
        }
        return new RetryUtil.RetryConf<>(initialDelay.toMillis(), settings.getMaxRetries(), settings.getMultiplier(), maxDelay.toMillis(),
                TimeUnit.MILLISECONDS, task,
                context -> {
                    if (command.signal() != null) command.signal().checkInterruption();
                    return false;
                },
                retryContext -> {
                    ModelCommand failed = currentAttempt.get();
                    String failedResponseId = failed != null ? failed.responseId() : command.responseId();
                    log.warn("retrying model invocation: executionId={}, responseId={}, retryCount={}/{}, delayMs={}",
                            command.executionId(), failedResponseId, retryContext.retryCount(),
                            settings.getMaxRetries(), retryContext.delay());
                    if (command.runtimeEventPublisher() != null) {
                        command.runtimeEventPublisher().onInvokeRetry(InvokeRetryEvent.builder()
                                .executionId(command.executionId()).responseId(failedResponseId)
                                .metaData(command.eventMetaData()).retryCount(retryContext.retryCount())
                                .retryDelay(retryContext.delay()).timeUnit(retryContext.timeUnit()).build());
                    }
                },
                ModelRetryPolicy::shouldRetry);
    }

    /**
     * Publishes partial text / thinking as agent stream events and completes the future on the final response.
     */
    private StreamingModelResponseBehaveDecider streamingHandler(Execution execution, ExecutionControlSignal control,
                                                                String responseId, ModelInvocationUsage invocationUsage) {
        return new StreamingModelResponseBehaveDecider(
                context.getRuntimeEventPublisher(),
                context.getAgentEventPublisher(),
                StreamingModelResponseBehaveDecider.StreamingResponseContext.builder()
                        .executionId(execution.getId())
                        .agentId(execution.getAgentId())
                        .eventMetaData(execution.eventMetaData())
                        .responseId(responseId)
                        .invocationUsage(invocationUsage)
                        .future(new CompletableFuture<>())
                        .build(),
                control);
    }

    private List<ToolDefinition<?>> availableTools(List<String> allowedTools) {
        return ToolVisibility.select(context.getToolExecutionManager().toolRegistry().getTools().values(),
                allowedTools);
    }
}
