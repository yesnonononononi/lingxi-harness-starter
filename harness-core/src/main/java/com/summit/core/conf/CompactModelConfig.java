package com.summit.core.conf;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Connection of a dedicated summarization model, stated by a {@link TextModelConfig}.
 *
 * <p>Only the facts that may differ from the summary's caller: the protocol, the timeout and the retry
 * budget are inherited from the configuration that carries this block. So is the endpoint switch, which
 * a caller states once: {@link #appendEndpoint} is the exception, for a summary endpoint whose own
 * address ends differently from the request's.</p>
 *
 * <p>{@link #reasoningEffort} is the one call semantic a caller may state here: a preset literal
 * ({@code low}, {@code high}, ...) or a custom strength the endpoint takes verbatim. Leaving it null
 * keeps the framework's summary semantics — no strength stated, thinking off — so a summary only
 * spends its budget on reasoning once the caller asks for it.</p>
 */
@Builder(toBuilder = true)
@Jacksonized
public record CompactModelConfig(String baseUrl, String apiKey, String modelName, Boolean appendEndpoint,
                                 java.util.Map<String, String> headers, String reasoningEffort) {

    public CompactModelConfig {
        headers = ModelHeaders.normalize(headers);
    }

    /** A summarization connection with no custom static headers and no strength of its own. */
    public CompactModelConfig(String baseUrl, String apiKey, String modelName, Boolean appendEndpoint) {
        this(baseUrl, apiKey, modelName, appendEndpoint, java.util.Map.of(), null);
    }

    /** A summarization connection that keeps the endpoint switch of the request it serves. */
    public CompactModelConfig(String baseUrl, String apiKey, String modelName) {
        this(baseUrl, apiKey, modelName, null, java.util.Map.of(), null);
    }
}
