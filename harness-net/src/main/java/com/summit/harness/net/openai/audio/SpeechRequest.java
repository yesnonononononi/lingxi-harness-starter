package com.summit.harness.net.openai.audio;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Wire body of {@code POST /audio/speech}. Null fields are omitted so the provider applies its defaults. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record SpeechRequest(
        String model,
        String input,
        String voice,
        @JsonProperty("response_format") String responseFormat,
        Double speed,
        String instructions
) {
}
