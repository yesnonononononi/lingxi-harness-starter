package com.summit.harness.net.transport;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NonRetriableModelException;

import java.net.URI;

/**
 * The URL one model request is sent to.
 *
 * <p>The configured address is the complete endpoint and is used verbatim: nothing here appends a
 * family, an operation or a trailing {@code /chat/completions}. A relay that serves its own path
 * would otherwise be unreachable, because the appended segment silently replaced the configured
 * one.</p>
 *
 * <p>Every modality resolves through this single method, so a chat, an image and an audio
 * configuration obey the same rule and the same failure.</p>
 */
public final class ModelEndpoints {

    private ModelEndpoints() {
    }

    /**
     * @param config connection configuration; its base URL is the complete endpoint
     * @param label  provider label used in the failure messages, for example {@code Audio}
     * @return the configured endpoint, unchanged
     */
    public static URI resolve(ModelConfig config, String label) {
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new NonRetriableModelException(label + " model base URL is not configured; "
                    + "the complete request endpoint is required", null);
        }
        URI endpoint;
        try {
            endpoint = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException error) {
            throw new NonRetriableModelException("Invalid " + label + " model base URL: " + baseUrl, null);
        }
        if (!("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))
                || endpoint.getHost() == null || endpoint.getRawUserInfo() != null
                || endpoint.getRawFragment() != null || endpoint.getRawPath().startsWith("//")) {
            throw new NonRetriableModelException(label
                    + " model base URL must be an HTTP(S) endpoint without credentials or a fragment", null);
        }
        return endpoint;
    }
}
