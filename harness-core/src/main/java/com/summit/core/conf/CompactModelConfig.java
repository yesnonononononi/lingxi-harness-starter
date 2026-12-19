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
 */
@Builder(toBuilder = true)
@Jacksonized
public record CompactModelConfig(String baseUrl, String apiKey, String modelName, Boolean appendEndpoint,
                                 java.util.Map<String, String> headers) {

    public CompactModelConfig {
        headers = ModelHeaders.normalize(headers);
    }

    /** A summarization connection with no custom static headers. */
    public CompactModelConfig(String baseUrl, String apiKey, String modelName, Boolean appendEndpoint) {
        this(baseUrl, apiKey, modelName, appendEndpoint, java.util.Map.of());
    }

    /** A summarization connection that keeps the endpoint switch of the request it serves. */
    public CompactModelConfig(String baseUrl, String apiKey, String modelName) {
        this(baseUrl, apiKey, modelName, null, java.util.Map.of());
    }
}
