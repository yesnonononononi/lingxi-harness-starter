package com.summit.core.model.command;

import com.summit.core.agent.Audio;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.audio.TranscriptionOptions;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import lombok.Builder;

import java.util.Map;

/** One speech-to-text invocation: the recording to transcribe, and the per-call options for it. */
@Builder
public record TranscriptionCommand(
        String executionId,
        String responseId,
        Audio audio,
        TranscriptionOptions options,
        ExecutionControlSignal signal,
        RuntimeEventPublisher runtimeEventPublisher,
        ModelRetryConfig retryConfig,
        ModelInvocationUsage invocationUsage,
        Runnable beforeAttempt,
        Map<String, Object> eventMetaData,
        Map<String, String> requestHeaders
) implements ModelCommand<AudioModelConfig, Transcription> {

    public TranscriptionCommand {
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
        requestHeaders = com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
    }
}
