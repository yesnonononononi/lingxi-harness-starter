package openAi.transport;

import com.summit.core.conf.ModelConfig;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** Builds the POST every provider call shares: timeout, bearer credential and custom headers. */
public final class OpenAiRequests {

    private OpenAiRequests() {
    }

    /**
     * @param config        connection configuration supplying the credential and the timeout
     * @param endpoint      absolute endpoint of the operation
     * @param contentType   content type of the prepared body
     * @param defaultTimeout timeout to use when the configuration states none
     * @param customHeaders provider-specific headers; {@code null} means none
     */
    public static HttpRequest.Builder post(ModelConfig config, URI endpoint, String contentType,
                                          Duration defaultTimeout, Map<String, String> customHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Objects.requireNonNullElse(config.getTimeout(), defaultTimeout));
        if (config.getApiKey() != null) builder.header("Authorization", "Bearer " + config.getApiKey());
        if (customHeaders != null) customHeaders.forEach(builder::setHeader);
        return builder.setHeader("Content-Type", contentType);
    }
}
