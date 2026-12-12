package com.summit.core.model;

import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import lombok.Builder;

import java.util.Map;

/** One text-to-speech invocation: the text to read, and nothing else the model could answer with. */
@Builder
public record SpeechCommand(
        String executionId,
        String responseId,
        String text,
        AudioGenerationOptions audioOptions,
        ExecutionControlSignal signal,
        RuntimeEventPublisher runtimeEventPublisher,
        ModelRetryConfig retryConfig,
        ModelInvocationUsage invocationUsage,
        Runnable beforeAttempt,
        Map<String, Object> eventMetaData
) implements ModelCommand {

    public SpeechCommand {
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }
}
