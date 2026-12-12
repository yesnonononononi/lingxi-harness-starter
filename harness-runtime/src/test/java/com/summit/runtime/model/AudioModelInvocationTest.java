package com.summit.runtime.model;

import com.summit.core.agent.Audio;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.conversation.message.ContentType;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.audio.TranscriptionOptions;
import com.summit.core.model.ModalityOptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The audio channel is selected like any other media channel and settles a round without usage. */
class AudioModelInvocationTest {

    @Test
    void configuredAudioProviderReadsTheLatestUserTextAndKeepsTheSpeechAsTheRoundOutput() throws Exception {
        ModelProviderRegistry<AudioModel> audio = new ModelProviderRegistry<>();
        audio.register(new ModelProvider<>() {
            public String name() { return "default-audio-model"; }
            public AudioModel create(ModelConfig config) { return new RecordingAudioModel(); }
        });
        DefaultRequestModelInvokerFactory factory = new DefaultRequestModelInvokerFactory("default", ModelConfig.builder().build(),
                new ModelProviderRegistry<>(), new ModelProviderRegistry<>(),
                new ModelChannels(List.of(new ModelChannel<>(ContentType.AUDIO, audio, DefaultAudioModelInvoker::new)),
                        Map.of("default-audio-model", ModelConfig.builder().baseUrl("https://audio.example/v1").build())));

        RequestModelInvokerFactory.Selection selection = factory.select("default-audio-model");
        assertFalse(selection.streaming());
        ModelInvocationUsage usage = new ModelInvocationUsage();
        ChatResponseEntity response = selection.invoker().invoke(() -> ModelChatCommand.builder().responseId("7")
                .invocationUsage(usage)
                .chatRequest(ChatRequestEntity.builder()
                        .messages(List.of(UserMessageEntity.from("old line"), UserMessageEntity.from("read this aloud")))
                        .modalityOptions(ModalityOptions.builder()
                                .audio(AudioGenerationOptions.builder().voice("coral").build()).build())
                        .build())
                .build());

        assertEquals("7", response.getResponseId());
        assertEquals("audio/mpeg", response.getMeta().getAudios().getFirst().mimeType());
        assertNotNull(response.getMetrics(), "a media round reports its own duration");
        assertNull(usage.finish(), "speech reports no usage, so nothing is collected");
    }

    @Test
    void aBlankPromptFailsBeforeTheModelIsCalled() {
        DefaultAudioModelInvoker invoker = new DefaultAudioModelInvoker(new AudioModel() {
            public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
                throw new AssertionError("must not call the model");
            }

            public Transcription transcribe(Audio audio, TranscriptionOptions options) {
                throw new AssertionError("must not transcribe");
            }
        });
        assertThrows(IllegalArgumentException.class, () -> invoker.invoke(() -> ModelChatCommand.builder()
                .chatRequest(ChatRequestEntity.builder().messages(List.of(UserMessageEntity.from("   "))).build()).build()));
        assertThrows(IllegalArgumentException.class, () -> invoker.invoke(() -> ModelChatCommand.builder()
                .chatRequest(ChatRequestEntity.builder().messages(List.of()).build()).build()));
    }

    private static final class RecordingAudioModel implements AudioModel {
        @Override
        public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
            assertEquals("read this aloud", text);
            assertEquals("coral", options.voice());
            return ChatResponseEntity.builder()
                    .aiMessageEntity(com.summit.core.conversation.message.AiMessageEntity.builder()
                            .attachments(GeneratedAttachments.ofAudios(List.of(Audio.from("YXVkaW8="))))
                            .toolCalls(List.of()).build())
                    .meta(ChatResponseEntity.Meta.builder()
                            .attachments(GeneratedAttachments.ofAudios(List.of(Audio.from("YXVkaW8="))))
                            .finishReason(ChatResponseEntity.FinishReason.OTHER).build())
                    .metrics(ResponseMetrics.nonStreaming(1))
                    .build();
        }

        @Override
        public Transcription transcribe(Audio audio, TranscriptionOptions options) {
            throw new AssertionError("not used in this round");
        }
    }
}
