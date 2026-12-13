package com.summit.runtime.model;

import com.summit.core.agent.Audio;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.command.TranscriptionCommand;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.audio.TranscriptionOptions;
import com.summit.runtime.model.invoker.SpeechInvoker;
import com.summit.runtime.model.invoker.TranscriptionInvoker;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Speech and transcription are invocations of their own, sharing the wrapper chat already uses. */
class AudioModelInvocationTest {

    private final List<String> spoken = new ArrayList<>();

    @Test
    void speechReadsExactlyTheCommandTextAndSettlesNoUsage() throws Exception {
        ModelInvocationUsage usage = new ModelInvocationUsage();
        ChatResponseEntity response = new SpeechInvoker(new AudioModel() {
            public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
                spoken.add(text + "/" + options.voice());
                return ChatResponseEntity.builder()
                        .meta(ChatResponseEntity.Meta.builder()
                                .attachments(GeneratedAttachments.ofAudios(List.of(Audio.from("YXVkaW8=")))).build())
                        .build();
            }

            public Transcription transcribe(Audio audio, TranscriptionOptions options) {
                throw new AssertionError("must not transcribe");
            }
        }).invoke(() -> SpeechCommand.builder().responseId("7").invocationUsage(usage)
                .text("read this aloud")
                .audioOptions(AudioGenerationOptions.builder().voice("coral").build()).build());

        assertEquals(List.of("read this aloud/coral"), spoken);
        assertEquals("7", response.getResponseId());
        assertEquals("audio/mpeg", response.getMeta().getAudios().getFirst().mimeType());
        assertNotNull(response.getMetrics(), "a speech round reports its own duration");
        assertNull(usage.finish(), "speech reports no usage, so nothing is collected");
    }

    @Test
    void transcriptionReturnsTheConversionAndSettlesTheUsageItsProviderReported() throws Exception {
        ModelInvocationUsage usage = new ModelInvocationUsage();
        Transcription transcription = new TranscriptionInvoker(new AudioModel() {
            public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
                throw new AssertionError("must not speak");
            }

            public Transcription transcribe(Audio audio, TranscriptionOptions options) {
                return new Transcription("hello", 1.5, TokenUsageEntity.of(9, 4, 5));
            }
        }).invoke(() -> TranscriptionCommand.builder().responseId("8").invocationUsage(usage).build());

        assertEquals("hello", transcription.text());
        assertEquals(9, usage.finish().getTotalTokens());
    }

    @Test
    void aRetriableAudioFailureGoesThroughTheSameAttemptWrapper() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ModelRetryConfig retry = ModelRetryConfig.builder().enabled(true).maxRetries(2)
                .initialDelay(Duration.ofMillis(1)).maxDelay(Duration.ofMillis(2)).build();

        ChatResponseEntity response = new SpeechInvoker(new AudioModel() {
            public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
                if (calls.incrementAndGet() < 2) throw new RetriableModelException("temporary", null);
                return ChatResponseEntity.builder().build();
            }

            public Transcription transcribe(Audio audio, TranscriptionOptions options) {
                throw new AssertionError("must not transcribe");
            }
        }).invoke(() -> SpeechCommand.builder().responseId("9").retryConfig(retry).text("again").build());

        assertEquals(2, calls.get());
        assertEquals("9", response.getResponseId());
    }
}
