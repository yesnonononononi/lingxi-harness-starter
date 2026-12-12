package openAi.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;

/**
 * Maps a failed provider response onto the retry contract the runtime already understands.
 *
 * <p>Shared by every modality so that "which status is worth retrying" and "how much of the
 * provider's own error text reaches the log" are answered once.</p>
 */
public final class ModelHttpErrors {

    /**
     * Longest server-provided error text echoed into an exception message.
     *
     * <p>The provider's {@code error.message} is what tells an operator whether a request was rejected
     * for its size, its prompt or its account; dropping it turned every failure into a bare status
     * code. It is truncated all the same, because a misconfigured base URL can answer with an HTML
     * page whose text has no place in a log line or in a retry decision.</p>
     */
    private static final int MAX_ERROR_DETAIL_LENGTH = 300;

    private ModelHttpErrors() {
    }

    /**
     * Throws the exception a non-2xx response deserves, and returns normally for a successful one.
     *
     * @param label     provider label, for example {@code Image}
     * @param operation operation that failed, for example {@code speech}
     * @param status    HTTP status of the response
     * @param body      raw response body, may be {@code null} or an error document
     * @param mapper    mapper used to read the provider's error document; may be {@code null} when the
     *                  caller has none, in which case only the status is reported
     */
    public static void throwIfFailed(String label, String operation, int status, String body, ObjectMapper mapper) {
        if (status >= 200 && status < 300) return;
        throw failure(label, operation, status, body, mapper);
    }

    /**
     * The exception a failed response deserves, for callers that must throw it themselves — a binary
     * response has no parsed body to hand to {@link #throwIfFailed}.
     */
    public static RuntimeException failure(String label, String operation, int status, String body, ObjectMapper mapper) {
        String message = label + " " + operation + " failed with HTTP " + status + detailOf(body, mapper);
        return status == 408 || status == 429 || status >= 500
                ? new RetriableModelException(message, null)
                : new NonRetriableModelException(message, null);
    }

    /** {@code ": <error.message>"} when the body carries one, otherwise an empty string. */
    private static String detailOf(String body, ObjectMapper mapper) {
        String message = messageOf(body, mapper);
        return message == null ? "" : ": " + message;
    }

    private static String messageOf(String body, ObjectMapper mapper) {
        if (mapper == null || body == null || body.isBlank()) return null;
        try {
            JsonNode root = mapper.readTree(body);
            if (root == null) return null;
            String message = root.path("error").path("message").asText(null);
            if (message == null || message.isBlank()) return null;
            String stripped = message.strip();
            return stripped.length() <= MAX_ERROR_DETAIL_LENGTH
                    ? stripped : stripped.substring(0, MAX_ERROR_DETAIL_LENGTH) + "...";
        } catch (JsonProcessingException unparseable) {
            // A gateway page or a truncated body: the status code is all that is left to report.
            return null;
        }
    }
}
