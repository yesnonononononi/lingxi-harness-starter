package com.summit.harness.net.openai.audio;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Audio;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.audio.TranscriptionOptions;
import lombok.RequiredArgsConstructor;
import com.summit.harness.net.openai.transport.MultipartBody;
import com.summit.harness.net.transport.ModelEndpoints;
import com.summit.harness.net.transport.ModelHttpRequests;
import com.summit.harness.net.transport.ProviderErrors;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * OpenAI audio endpoints: {@code /audio/speech} reads text aloud, {@code /audio/transcriptions} turns
 * speech back into text.
 *
 * <p>Speech answers with audio bytes and no usage at all, so the response carries a synthesized
 * {@link Audio} attachment and leaves {@code tokenUsage} {@code null} — the runtime already treats an
 * unknown usage as "not collected". Transcription answers with text plus whichever usage the model
 * reports, tokens or billed seconds.</p>
 */
@RequiredArgsConstructor
public class DefaultAudioModel implements AudioModel {
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);
    private static final String LABEL = "Audio";

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final AudioModelConfig modelConfig;

    @Override
    public ChatResponseEntity speech(String text, AudioGenerationOptions options) {
        return speech(text, options, java.util.Map.of());
    }

    @Override
    public ChatResponseEntity speech(String text, AudioGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (text == null || text.isBlank()) throw new NonRetriableModelException("Speech text must be non-blank", null);
        AudioGenerationOptions effective = Objects.requireNonNullElse(options, AudioGenerationOptions.EMPTY);
        SpeechRequest body = new SpeechRequest(modelConfig.getModelName(), text, effective.voice(),
                effective.responseFormat(), effective.speed(), effective.instructions());
        String contentType = mimeTypeOf(effective.responseFormat());

        HttpRequest request;
        try {
            request = ModelHttpRequests.post(modelConfig,
                            ModelEndpoints.resolve(modelConfig, LABEL), java.util.Map.of(), requestHeaders,
                            DEFAULT_TIMEOUT)
                    .setHeader("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
        } catch (JsonProcessingException error) {
            throw new NonRetriableModelException("Cannot serialize audio speech request", error);
        }

        String base64 = Base64.getEncoder().encodeToString(sendForBytes("speech", request));
        if (base64.length() > Audio.MAX_INLINE_BASE64_LENGTH) {
            throw new NonRetriableModelException("Generated speech is too large to carry inline: "
                    + base64.length() + " base64 characters", null);
        }
        Audio speech = Audio.from(base64, contentType);
        return ChatResponseEntity.builder()
                .aiMessageEntity(AiMessageEntity.builder()
                        .toolCalls(List.of())
                        .attachments(GeneratedAttachments.ofAudios(List.of(speech))).build())
                .meta(ChatResponseEntity.Meta.builder()
                        .attachments(GeneratedAttachments.ofAudios(List.of(speech)))
                        .finishReason(ChatResponseEntity.FinishReason.OTHER).build())
                .build();
    }

    @Override
    public Transcription transcribe(Audio audio, TranscriptionOptions options) {
        return transcribe(audio, options, java.util.Map.of());
    }

    @Override
    public Transcription transcribe(Audio audio, TranscriptionOptions options, java.util.Map<String, String> requestHeaders) {
        if (audio == null) throw new NonRetriableModelException("Transcription requires audio", null);
        byte[] bytes = payloadOf(audio);
        TranscriptionOptions effective = Objects.requireNonNullElse(options, TranscriptionOptions.EMPTY);
        MultipartBody.Body body = new MultipartBody()
                .file("file", "audio" + extensionOf(audio.mimeType()), audio.mimeType(), bytes)
                .text("model", modelConfig.getModelName())
                .text("language", effective.language())
                .text("prompt", effective.prompt())
                .text("response_format", effective.responseFormat())
                .build();
        HttpRequest request = ModelHttpRequests.post(modelConfig,
                        ModelEndpoints.resolve(modelConfig, LABEL), java.util.Map.of(), requestHeaders, DEFAULT_TIMEOUT)
                .setHeader("Content-Type", body.contentType())
                .POST(body.publisher()).build();

        TranscriptionResponse response = readTranscription(send("transcriptions", request));
        return new Transcription(response.getText(), durationOf(response), usageOf(response.getUsage()));
    }

    private byte[] payloadOf(Audio audio) {
        String base64 = audio.getBase64Data();
        if (base64 == null || base64.isBlank()) {
            throw new NonRetriableModelException("Transcription requires inline audio data; a provider URL is not read here", null);
        }
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException error) {
            throw new NonRetriableModelException("Invalid base64 audio payload", error);
        }
    }

    private byte[] sendForBytes(String operation, HttpRequest request) {
        try {
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw ProviderErrors.failure(LABEL + " " + operation, status, new String(response.body()), mapper, null);
            }
            return response.body();
        } catch (IOException error) {
            throw new RetriableModelException("Audio " + operation + " transport failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new NonRetriableModelException("Audio " + operation + " interrupted", error);
        }
    }

    private String send(String operation, HttpRequest request) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            ProviderErrors.throwIfFailed(LABEL + " " + operation, response.statusCode(), response.body(), mapper, null);
            return response.body();
        } catch (IOException error) {
            throw new RetriableModelException("Audio " + operation + " transport failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new NonRetriableModelException("Audio " + operation + " interrupted", error);
        }
    }

    private TranscriptionResponse readTranscription(String body) {
        try {
            TranscriptionResponse response = mapper.readValue(body, TranscriptionResponse.class);
            return response == null ? new TranscriptionResponse() : response;
        } catch (JsonProcessingException error) {
            throw new NonRetriableModelException("Invalid response for audio transcriptions", null);
        }
    }

    private static Double durationOf(TranscriptionResponse response) {
        if (response.getDuration() != null) return response.getDuration();
        return response.getUsage() == null ? null : response.getUsage().getSeconds();
    }

    private static TokenUsageEntity usageOf(TranscriptionResponse.Usage usage) {
        if (usage == null || !"tokens".equals(usage.getType())) return null;
        int input = usage.getInputTokens() == null ? 0 : usage.getInputTokens();
        int output = usage.getOutputTokens() == null ? 0 : usage.getOutputTokens();
        int total = usage.getTotalTokens() == null ? input + output : usage.getTotalTokens();
        return TokenUsageEntity.of(total, input, output);
    }

    private static String mimeTypeOf(String responseFormat) {
        String format = responseFormat == null ? "mp3" : responseFormat.toLowerCase(Locale.ROOT);
        return switch (format) {
            case "mp3" -> "audio/mpeg";
            case "opus" -> "audio/opus";
            case "aac" -> "audio/aac";
            case "flac" -> "audio/flac";
            case "wav" -> "audio/wav";
            case "pcm" -> "audio/pcm";
            default -> throw new NonRetriableModelException("Unsupported audio response format: " + responseFormat, null);
        };
    }

    private static String extensionOf(String mimeType) {
        return switch (mimeType.toLowerCase(Locale.ROOT)) {
            case "audio/mpeg", "audio/mp3" -> ".mp3";
            case "audio/wav", "audio/x-wav" -> ".wav";
            case "audio/mp4", "audio/m4a", "audio/x-m4a" -> ".m4a";
            case "audio/webm" -> ".webm";
            case "audio/ogg", "audio/opus" -> ".ogg";
            case "audio/flac", "audio/x-flac" -> ".flac";
            default -> throw new NonRetriableModelException("Unsupported audio content type: " + mimeType, null);
        };
    }
}
