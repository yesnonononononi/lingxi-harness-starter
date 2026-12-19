package com.summit.core.model.audio;

import com.summit.core.agent.Audio;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.Model;

/**
 * Audio modality model: reads text aloud and turns speech back into text.
 *
 * <p>Both directions live in one interface because they share a provider, an endpoint family and a
 * connection; a provider that cannot serve one of them fails that call loudly instead of silently
 * degrading.</p>
 */
public interface AudioModel extends Model {

    /**
     * Reads the given text aloud.
     *
     * @param text    text to synthesize; must be non-blank
     * @param options per-call specifications, {@code null} meaning the model's own defaults
     * @return the synthesized speech as an {@link Audio} attachment
     */
    ChatResponseEntity speech(String text, AudioGenerationOptions options);

    /**
     * Transcribes one audio payload into text.
     *
     * @param audio   audio to transcribe, inline or by provider URL
     * @param options per-call specifications, {@code null} meaning the model's own defaults
     * @return the transcription plus the usage the provider reported
     */
    Transcription transcribe(Audio audio, TranscriptionOptions options);

    /** Reads the given text aloud with per-call dynamic request headers. */
    default ChatResponseEntity speech(String text, AudioGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return speech(text, options);
    }

    /** Transcribes one audio payload with per-call dynamic request headers. */
    default Transcription transcribe(Audio audio, TranscriptionOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return transcribe(audio, options);
    }
}
