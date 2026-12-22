package com.summit.harness.net.transport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;

import java.util.Locale;
import java.util.Set;

/**
 * The one place a failed provider response becomes a framework exception.
 *
 * <p>Every provider answers a rejected request with the same envelope — a status, usually an
 * {@code error} document, and on a 429 an error code that says whether a retry can help — so the
 * classification is decided here once instead of in each adapter. A quota exhaustion is terminal
 * whatever the status: retrying spends another request on an account that cannot pay for it.</p>
 *
 * <p>The message names what failed, the status, the model and endpoint the request went to, and the
 * provider's own words. The provider text is bounded to {@link #MAX_DETAIL_LENGTH} characters: a
 * rejected request body is explained once, but a misconfigured base URL can answer with an HTML page
 * whose text has no place in an error line a user reads.</p>
 */
public final class ProviderErrors {

    /** Error codes that mean "the account cannot spend anymore". */
    private static final Set<String> QUOTA_CODES = Set.of("insufficient_quota", "billing_hard_limit_reached",
            "billing_error", "organization_usage_limit_exceeded", "usage_limit_exceeded");

    /** Longest provider text echoed into an exception message. */
    private static final int MAX_DETAIL_LENGTH = 300;

    private ProviderErrors() {
    }

    /**
     * Throws the exception a non-2xx response deserves, and returns normally for a 2xx one.
     *
     * @param prefix what failed, for example {@code Image generations} or {@code Anthropic request}
     * @param status HTTP status of the response
     * @param body   raw response body; may be {@code null} or an error document
     * @param json   mapper that reads the provider's error document; may be {@code null}
     * @param target model and endpoint the request went to, or {@code null} when the caller cannot name them
     */
    public static void throwIfFailed(String prefix, int status, String body, ObjectMapper json, String target) {
        if (status >= 200 && status < 300) return;
        throw failure(prefix, status, body, json, target);
    }

    /**
     * The exception a failed response deserves, for callers that must throw it themselves — a binary
     * response has no parsed body to hand to {@link #throwIfFailed}.
     *
     * @return the exception, never {@code null}
     */
    public static RuntimeException failure(String prefix, int status, String body, ObjectMapper json, String target) {
        ProviderError error = ProviderError.read(body, json);
        String message = prefix + " failed with HTTP " + status
                + targetSuffix(target) + detailSuffix(error.detail());
        if (status == 429 && error.isQuota()) return new NonRetriableModelException(message, null);
        if (status == 408 || status == 429 || status >= 500) return new RetriableModelException(message, null);
        return new NonRetriableModelException(message, null);
    }

    /**
     * The exception an error event carries inside an otherwise successful stream.
     *
     * <p>A stream has already answered 200, so the frame itself is the only evidence: an exhausted
     * quota is terminal as it is on status, everything else is worth another attempt.</p>
     *
     * @param prefix what failed, for example {@code Model request}
     * @param error  the provider's parsed {@code error} object
     * @param target model and endpoint the request went to, or {@code null}
     * @return the exception, never {@code null}
     */
    public static RuntimeException streamFailure(String prefix, JsonNode error, String target) {
        ProviderError providerError = ProviderError.of(error, error == null ? null : error.toString());
        String message = prefix + " stream returned an error event"
                + targetSuffix(target) + detailSuffix(providerError.detail());
        return providerError.isQuota()
                ? new NonRetriableModelException(message, null)
                : new RetriableModelException(message, null);
    }

    private static String targetSuffix(String target) {
        return target == null || target.isBlank() ? "" : " [" + target + "]";
    }

    private static String detailSuffix(String detail) {
        return detail.isEmpty() ? "" : ": " + detail;
    }

    /**
     * The provider's error document, kept as evidence instead of being dropped after classification.
     *
     * <p>A body that is not an error document at all — a gateway page, a truncated read — is kept
     * verbatim: that text is usually the whole explanation.</p>
     *
     * @param type    the {@code error.type}, or {@code null}
     * @param code    the {@code error.code}, or {@code null}
     * @param message the {@code error.message}, or {@code null}
     * @param raw     the body as it arrived, or {@code null}
     */
    public record ProviderError(String type, String code, String message, String raw) {

        /** A response that carried no body at all. */
        static final ProviderError EMPTY = new ProviderError(null, null, null, null);

        /** Reads the error document of a response body, keeping the body itself when it is not one. */
        static ProviderError read(String body, ObjectMapper json) {
            if (body == null || body.isBlank()) return EMPTY;
            String raw = body.strip();
            if (json == null) return new ProviderError(null, null, null, raw);
            JsonNode error;
            try {
                JsonNode root = json.readTree(raw);
                error = root == null ? null : root.path("error");
            } catch (JsonProcessingException malformed) {
                // Not a provider error document: classify by status, but still say what came back.
                return new ProviderError(null, null, null, raw);
            }
            return of(error, raw);
        }

        /** Reads an already parsed {@code error} object, as an error event on a stream carries it. */
        static ProviderError of(JsonNode error, String raw) {
            if (error == null || !error.isObject()) return new ProviderError(null, null, null, raw);
            return new ProviderError(error.path("type").asText(null), error.path("code").asText(null),
                    error.path("message").asText(null), raw);
        }

        /** @return whether the document names an exhausted quota or a billing limit */
        boolean isQuota() {
            return isQuotaCode(code) || isQuotaCode(type);
        }

        /**
         * The provider's own words for this failure, bounded.
         *
         * @return the code or type with the message behind it, the message alone, or the raw body
         *         when the response was not an error document; empty when there is nothing to report
         */
        String detail() {
            String label = code != null && !code.isBlank() ? code : type;
            String text;
            if (label != null && !label.isBlank()) text = message == null ? label : label + ": " + message;
            else if (message != null) text = message;
            else text = raw == null ? "" : raw;
            if (text.length() <= MAX_DETAIL_LENGTH) return text;
            return text.substring(0, MAX_DETAIL_LENGTH) + "...";
        }

        private static boolean isQuotaCode(String candidate) {
            if (candidate == null || candidate.isBlank()) return false;
            String code = candidate.strip().toLowerCase(Locale.ROOT);
            return QUOTA_CODES.contains(code) || code.startsWith("billing_");
        }
    }
}
