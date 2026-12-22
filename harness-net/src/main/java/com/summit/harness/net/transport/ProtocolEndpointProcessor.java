package com.summit.harness.net.transport;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.command.TranscriptionCommand;

import java.util.Map;

/**
 * Completes a configuration that states a base URL instead of a complete endpoint.
 *
 * <p>The framework knows where each protocol serves each operation, and a caller that stores
 * {@code https://api.openai.com/v1} should not have to restate that knowledge per model. It is
 * therefore completed here, once, before the gateway routes: no provider decides a path, so no
 * provider can decide a different one.</p>
 *
 * <p>Nothing is appended unless the configuration asks for it ({@code ModelConfig.appendEndpoint}).
 * A configured URL is otherwise the complete endpoint and is sent verbatim, because a relay that
 * serves its own path would be unreachable if a segment were bolted on.</p>
 *
 * <p>A base URL is recognized by its {@code /v1} suffix, which is where every supported protocol puts
 * its version. A URL that ends differently is refused rather than joined: appending an operation to
 * something that is not a base lands the request on a path nobody configured, and the failure at the
 * wire says nothing about what happened.</p>
 */
public final class ProtocolEndpointProcessor implements ModelConfigProcessor {

    private static final String BASE_SUFFIX = "/v1";

    /** Completes one family's configuration with the endpoint, keeping its declared type. */
    private interface Completion {
        ModelConfig complete(ModelConfig config, String endpoint);
    }

    private static final Completion TEXT =
            (config, endpoint) -> config.asText().toBuilder().baseUrl(endpoint).build();
    private static final Completion VISION =
            (config, endpoint) -> config.asVision().toBuilder().baseUrl(endpoint).build();
    private static final Completion AUDIO =
            (config, endpoint) -> config.asAudio().toBuilder().baseUrl(endpoint).build();

    /** What one operation adds to a base URL, and how the configuration it belongs to is completed. */
    private record Operation(String path, Completion completion) {
    }

    private static final Map<ModelProtocol, Map<Class<? extends ModelCommand<?, ?>>, Operation>> OPERATIONS =
            Map.of(
                    ModelProtocol.OPENAI, Map.of(
                            ModelChatCommand.class, new Operation("/chat/completions", TEXT),
                            ImageCommand.class, new Operation("/images/generations", VISION),
                            ImageEditCommand.class, new Operation("/images/edits", VISION),
                            SpeechCommand.class, new Operation("/audio/speech", AUDIO),
                            TranscriptionCommand.class, new Operation("/audio/transcriptions", AUDIO)),
                    ModelProtocol.ANTHROPIC, Map.of(
                            ModelChatCommand.class, new Operation("/messages", TEXT)));

    @Override
    public ModelConfig process(ModelConfig config, Class<? extends ModelCommand<?, ?>> commandType) {
        if (config == null || !Boolean.TRUE.equals(config.getAppendEndpoint())) {
            return config;
        }
        Operation operation = operationOf(config.getProtocol(), commandType);
        if (operation == null) {
            // No such operation for that protocol: routing names the missing route better than this can,
            // and a configuration without a base URL is reported by the provider that sends it.
            return config;
        }
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return config;
        }
        String base = trimTrailingSlashes(baseUrl.trim());
        if (!base.endsWith(BASE_SUFFIX)) {
            throw new NonRetriableModelException("Model endpoint " + baseUrl + " cannot have an operation appended: "
                    + "a base URL has to end with " + BASE_SUFFIX + ", which would have made it " + base
                    + operation.path() + ". Send the complete endpoint, or state a base URL ending with "
                    + BASE_SUFFIX + ".", null);
        }
        return operation.completion().complete(config, base + operation.path());
    }

    private static Operation operationOf(ModelProtocol protocol, Class<? extends ModelCommand<?, ?>> commandType) {
        if (protocol == null || commandType == null) return null;
        return OPERATIONS.getOrDefault(protocol, Map.of()).get(commandType);
    }

    private static String trimTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
