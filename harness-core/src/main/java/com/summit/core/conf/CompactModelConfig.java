package com.summit.core.conf;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Connection of a dedicated summarization model, stated by a {@link TextModelConfig}.
 *
 * <p>Only the facts that may differ from the summary's caller: the protocol, the timeout and the retry
 * budget are inherited from the configuration that carries this block.</p>
 */
@Builder(toBuilder = true)
@Jacksonized
public record CompactModelConfig(String baseUrl, String apiKey, String modelName) {
}
