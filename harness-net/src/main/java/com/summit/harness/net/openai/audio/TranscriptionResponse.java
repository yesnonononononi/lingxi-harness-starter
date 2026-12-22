package com.summit.harness.net.openai.audio;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/** Wire response of {@code POST /audio/transcriptions}. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
class TranscriptionResponse {

    private String text;
    /** Seconds of audio, reported by the duration-based models. */
    private Double duration;
    private Usage usage;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class Usage {
        /** {@code tokens} for the transcriptions models, {@code duration} for the whisper family. */
        private String type;
        @JsonProperty("input_tokens")
        private Integer inputTokens;
        @JsonProperty("output_tokens")
        private Integer outputTokens;
        @JsonProperty("total_tokens")
        private Integer totalTokens;
        /** Seconds billed, when the provider reports duration instead of tokens. */
        private Double seconds;
    }
}
