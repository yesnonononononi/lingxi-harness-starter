package com.summit.core.model.audio;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/** Per-call speech specifications; an absent field keeps the provider's own default. */
@Builder(toBuilder = true)
@Jacksonized
public record AudioGenerationOptions(String voice, String responseFormat, Double speed, String instructions) {

    public static final AudioGenerationOptions EMPTY = new AudioGenerationOptions(null, null, null, null);

    public AudioGenerationOptions {
        if (voice != null && voice.isBlank()) throw new IllegalArgumentException("Audio voice must be non-blank");
        if (responseFormat != null && responseFormat.isBlank()) {
            throw new IllegalArgumentException("Audio response format must be non-blank");
        }
        if (speed != null && (speed < 0.25 || speed > 4.0)) {
            throw new IllegalArgumentException("Audio speed must be within 0.25 - 4.0");
        }
        if (instructions != null && instructions.isBlank()) {
            throw new IllegalArgumentException("Audio instructions must be non-blank");
        }
    }
}
