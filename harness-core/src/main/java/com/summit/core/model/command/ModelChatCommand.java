package com.summit.core.model.command;


import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.streaming.StreamingModelResponseHandler;

import com.summit.core.runtime.loop.ExecutionControlSignal;
import lombok.Builder;
import java.util.Map;

@Builder
public record ModelChatCommand(
        String executionId,
        String responseId,
        ChatRequestEntity chatRequest,
        ExecutionControlSignal signal,
        StreamingModelResponseHandler streamingChatResponseHandler,
        boolean streaming,
        boolean thinking,
        RuntimeEventPublisher runtimeEventPublisher,
        AgentEventPublisher agentEventPublisher,
        ModelRetryConfig retryConfig,
        ModelInvocationUsage invocationUsage,
        Runnable beforeAttempt,
        Map<String, Object> eventMetaData,
        Map<String, String> requestHeaders
) implements ModelCommand<TextModelConfig, ChatResponseEntity> {
    public ModelChatCommand {
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
        requestHeaders = com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
    }
}
