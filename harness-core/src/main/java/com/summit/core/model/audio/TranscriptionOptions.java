package com.summit.core.model.audio;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/** Per-call transcription specifications; an absent field keeps the provider's own default. */
@Builder(toBuilder = true)
@Jacksonized
public record TranscriptionOptions(String language, String prompt, String responseFormat) {

    public static final TranscriptionOptions EMPTY = new TranscriptionOptions(null, null, null);

    public TranscriptionOptions {
        if (language != null && language.isBlank()) throw new IllegalArgumentException("Transcription language must be non-blank");
        if (prompt != null && prompt.isBlank()) throw new IllegalArgumentException("Transcription prompt must be non-blank");
        if (responseFormat != null && responseFormat.isBlank()) {
            throw new IllegalArgumentException("Transcription response format must be non-blank");
        }
    }
}
