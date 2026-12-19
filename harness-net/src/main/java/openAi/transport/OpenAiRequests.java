package openAi.transport;

import com.summit.core.conf.ModelConfig;
import transport.ModelHttpHeaders;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** Builds the POST every provider call shares: timeout, bearer credential and merged custom headers. */
public final class OpenAiRequests {

    private OpenAiRequests() {
    }

    /**
     * @param config         connection configuration supplying credential, timeout and static headers
     * @param endpoint       absolute endpoint of the operation
     * @param contentType    content type of the prepared body
     * @param defaultTimeout timeout to use when the configuration states none
     * @param requestHeaders per-request dynamic headers merged on top of {@link ModelConfig#headersOrEmpty()};
     *                       {@code null} means none
     */
    public static HttpRequest.Builder post(ModelConfig config, URI endpoint, String contentType,
                                          Duration defaultTimeout, Map<String, String> requestHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Objects.requireNonNullElse(config.getTimeout(), defaultTimeout));
        if (config.getApiKey() != null) builder.header("Authorization", "Bearer " + config.getApiKey());
        ModelHttpHeaders.apply(builder, config.headersOrEmpty(), requestHeaders);
        return builder.setHeader("Content-Type", contentType);
    }
}
