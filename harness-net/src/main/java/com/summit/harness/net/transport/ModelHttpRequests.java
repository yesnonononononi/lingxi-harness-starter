package com.summit.harness.net.transport;

import com.summit.core.conf.ModelConfig;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the POST every provider call shares.
 *
 * <p>One construction means one place answers three questions the same way for a chat, an image and
 * an audio call: how a timeout falls back when the configuration states none, what a missing
 * credential looks like (no {@code Authorization} header at all, never {@code Bearer null}), and how
 * headers rank — protocol defaults, then the configuration's static headers, then the per-request
 * ones.</p>
 *
 * <p>{@code Content-Type} is deliberately left to the caller, which sets it after this method so a
 * merged header can never clobber body framing.</p>
 */
public final class ModelHttpRequests {

    private ModelHttpRequests() {
    }

    /**
     * @param config          connection configuration supplying credential, timeout and static headers
     * @param endpoint        absolute endpoint of the operation
     * @param protocolHeaders headers the protocol requires, for example {@code anthropic-version}
     * @param requestHeaders  per-request dynamic headers; {@code null} means none
     * @param defaultTimeout  timeout to use when the configuration states none
     * @return a builder with the timeout, credential and every header except {@code Content-Type} set
     */
    public static HttpRequest.Builder post(ModelConfig config, URI endpoint, Map<String, String> protocolHeaders,
                                           Map<String, String> requestHeaders, Duration defaultTimeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Objects.requireNonNullElse(config.getTimeout(), defaultTimeout));
        if (config.getApiKey() != null) builder.header("Authorization", "Bearer " + config.getApiKey());
        protocolHeaders.forEach(builder::setHeader);
        ModelHttpHeaders.apply(builder, config.headersOrEmpty(), requestHeaders);
        return builder;
    }
}
