package com.summit.core.model;

import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import lombok.Builder;

import java.util.Map;

/** One image invocation: the prompt, its per-call options, and the control surface of a model call. */
@Builder
public record ImageCommand(
        String executionId,
        String responseId,
        String prompt,
        ImageGenerationOptions imageOptions,
        ExecutionControlSignal signal,
        RuntimeEventPublisher runtimeEventPublisher,
        ModelRetryConfig retryConfig,
        ModelInvocationUsage invocationUsage,
        Runnable beforeAttempt,
        Map<String, Object> eventMetaData
) implements ModelCommand {

    public ImageCommand {
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }
}
