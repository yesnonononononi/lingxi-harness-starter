package com.summit.runtime.compact;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Execution;
import com.summit.core.agent.AgentRequest;
import com.summit.core.compact.CompactInput;
import com.summit.core.compact.CompactInputCustomizer;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.compact.ContextCompacter;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.ContextUpdateEvent;
import com.summit.core.conversation.message.*;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionRepository;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolResultType;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Both automatic and tool-requested model compaction use the same generation pipeline.
 *
 * <p><b>Chained summarization</b> (§3.2): the first round of a trigger window summarizes the
 * rendered history, and every following round summarizes <b>the previous summary</b> instead of the
 * original history. Retrying the full history costs a full-size input for a result of the same
 * shape, while compressing the model's own previous output is both cheap and the thing the model
 * does best. The chain is stateless here: a rebuild replaces the history with the summary, so the
 * result of the rebuild <em>is</em> the next input — this class reads the session at call time and
 * therefore never holds per-execution state.</p>
 *
 * <p>How many rounds a window may run is decided by the caller
 * ({@code BoundaryChecker}), which also owns the attempt counter and the "summarization is closed"
 * latch on {@link Execution#getCompactionState()}.</p>
 */
@Slf4j
@Builder
public class DefaultModelCompacter implements ContextCompacter, ToolExecutor {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final Function<AgentRequest, RequestCompactModelResolver.CompactionModel> compactionModels;
    private final ModelGateway modelGateway;
    private final ExecutionRepository executions;
    private final ConversationManager conversationManager;
    private final ContextAttachmentProvider contextAttachmentProvider;
    private final ContextUsageReporter usage;
    private final CompactSummaryApplier summaryApplier;
    /**
     * Application rules over the compaction input; {@link CompactInputCustomizer#NONE} when none.
     */
    @Builder.Default
    private final CompactInputCustomizer inputCustomizer = CompactInputCustomizer.NONE;


    @Override
    public boolean compact(ContextCompactRequest request) {
        Execution execution = request.execution();
        CompactInput input = inputCustomizer.customize(execution,
                CompactInput.of(conversationManager.messages(execution)));
        if (input.messages().isEmpty()) return false;
        usage.publish(execution, ContextUpdateEvent.Phase.SQUEEZE_STARTED,
                ContextUpdateEvent.Band.SUMMARY, "Model compaction started");
        try {
            if (!summaryApplier.apply(generate(execution.getAgentRequest(), execution.getId(),
                    renderConversation(input.messages()), input.instructions()), execution)) {
                // STARTED is already out: every failure path closes the pair, otherwise consumers
                // stay on the in-flight state until the next plain UPDATE happens to arrive.
                usage.publish(execution, ContextUpdateEvent.Phase.SQUEEZE_COMPLETED,
                        ContextUpdateEvent.Band.SUMMARY, "Model compaction finished without rewriting the context");
                return false;
            }
            usage.publish(execution, ContextUpdateEvent.Phase.SQUEEZE_COMPLETED,
                    ContextUpdateEvent.Band.SUMMARY, "Model compaction completed");
            return true;
        } catch (Exception | StackOverflowError e) {
            // StackOverflowError is caught on purpose: it is an Error, so it would otherwise escape and
            // leave SQUEEZE_STARTED without its COMPLETED pair, keeping every consumer on "in flight".
            // Failing the squeeze is the correct outcome here; the context simply stays uncompressed.
            log.warn("Model compaction failed: executionId={}", execution.getId(), e);
            usage.publish(execution, ContextUpdateEvent.Phase.SQUEEZE_COMPLETED,
                    ContextUpdateEvent.Band.SUMMARY, "Model compaction failed");
            return false;
        }
    }

    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution execution) {
        AgentRequest request = executions == null ? null : executions.findById(execution.getExecutionId())
                .orElseThrow(() -> new IllegalStateException("Execution is unavailable for context compaction: "
                        + execution.getExecutionId())).getAgentRequest();
        String output = generate(request, execution.getExecutionId(), extractContext(execution.getArgs()), "");
        if (CompactSummaryResolver.resolve(output) == null) {
            return ToolExecuteResult.err("Compaction returned no usable summary");
        }
        return ToolExecuteResult.success(output, ToolResultType.CONTEXT_COMPACT);
    }


    private String generate(AgentRequest request, String executionId, String history, String instructions) {
        Optional<String> attachment = contextAttachmentProvider.attachment(executionId);
        String prompt = ContextCompactionPrompt.BASE_COMPACTION_PROMPT
                + (instructions.isBlank() ? "" : "\n\n" + instructions)
                + (attachment.isPresent() ? "\nPreserve the attached application state verbatim." : "");
        // Header and footer delimit the data. The footer repeats the task on purpose: it is the last
        // thing the model reads, and the transcript it just went through is full of instructions that
        // address an agent (goal state, "continue the work from there", tool invocations).
        StringBuilder payload = new StringBuilder(ContextCompactionPrompt.INPUT_HEADER).append(history);
        attachment.ifPresent(value -> payload.append("\n\n[PROTECTED APPLICATION STATE]\n").append(value));
        payload.append(ContextCompactionPrompt.INPUT_FOOTER);
        RequestCompactModelResolver.CompactionModel model = compactionModels.apply(request);
        java.util.Map<String, String> dynamicHeaders = request == null ? java.util.Map.of()
                : (model.reused() ? request.requestHeadersOrEmpty() : request.compactRequestHeadersOrEmpty());
        ChatRequestEntity chatRequest = ChatRequestEntity.builder()
                .headers(dynamicHeaders)
                .messages(List.of(
                        SystemMessageEntity.builder()
                                .text(prompt)
                                .build(),
                        UserMessageEntity.from(payload.toString())))
                .build();
        ChatResponseEntity response;
        try {
            response = modelGateway.invoke(model.config(), ModelChatCommand.class,
                    () -> ModelChatCommand.builder()
                            .chatRequest(chatRequest)
                            .requestHeaders(dynamicHeaders)
                            .retryConfig(model.retryConfig())
                            .build());
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("Context compaction model call failed", error);
        }
        return response.getAiMessageEntity().text();
    }

    /**
     * Renders the session messages into a plain-text history as the compact-model input.
     *
     * <p>Only the leading system message is skipped; every later one is emitted under a neutral
     * {@code [SystemNote]} label. Such messages are agent-facing instructions (the rebuilt session
     * carries "continue the work from there" plus the protected goal state) and reading them verbatim
     * as {@code [System]} is what made the compact model continue the task instead of summarizing it.</p>
     */
    private String renderConversation(List<Message> messages) {
        StringBuilder history = new StringBuilder();
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            if (i == 0 && message instanceof SystemMessageEntity) {
                continue;
            }
            if (message instanceof SystemMessageEntity systemMessage) {
                appendLine(history, "[SystemNote]", systemMessage.getText());
            } else if (message instanceof UserMessageEntity userMessage) {
                appendLine(history, "[User]", userMessage.text());
            } else if (message instanceof AiMessageEntity aiMessage) {
                appendLine(history, "[Assistant]", aiMessage.getText());
                if (aiMessage.getToolCalls() != null) {
                    for (ToolCallRequest call : aiMessage.getToolCalls()) {
                        if (call != null) {
                            appendLine(history, "[ToolInvocation]", call.name() + "(" + call.arguments() + ")");
                        }
                    }
                }
            } else if (message instanceof ToolMessageEntity toolMessage) {
                String toolName = toolMessage.getName() == null ? "" : toolMessage.getName();
                appendLine(history, "[ToolResult " + toolName + "]", toolMessage.getToolOutput());
            }
        }
        return history.toString();
    }

    private void appendLine(StringBuilder history, String label, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        history.append(label).append(": ").append(content).append("\n");
    }

    private String extractContext(String args) {
        if (args == null || args.isBlank()) {
            return args;
        }
        try {
            JsonNode node = OBJECT_MAPPER.readTree(args);
            if (node.isObject() && node.has("context")) {
                JsonNode context = node.get("context");
                return context.isTextual() ? context.asText() : context.toString();
            }
            return node.toString();
        } catch (Exception ignored) {
            return args;
        }
    }
}
