package com.summit.core.conf;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single normalization and merge contract for custom HTTP headers across every model protocol and
 * modality.
 *
 * <p>HTTP header names are case-insensitive (RFC 9110), so merging static connection headers with
 * per-request headers must deduplicate by lower-case name while preserving the winning entry's
 * original casing. Transport framing headers ({@code Host}, {@code Content-Length},
 * {@code Transfer-Encoding}, {@code Connection}, {@code Content-Type}) are owned by the HTTP
 * serializer and rejected up front rather than silently dropped or allowed to corrupt a multipart
 * boundary.</p>
 */
public final class ModelHeaders {

    private static final Set<String> RESERVED_HEADERS = Set.of(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "content-type"
    );

    private ModelHeaders() {
    }

    /**
     * Validates and normalizes a single header map into an immutable snapshot.
     *
     * @param headers raw headers; {@code null} or empty returns {@link Map#of()}
     * @return immutable map with case-insensitive deduplication preserving original key casing
     */
    public static Map<String, String> normalize(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        return merge(headers, null);
    }

    /**
     * Merges static connection headers with per-request dynamic headers; on case-insensitive name
     * collision, {@code override} wins and replaces the key's casing as well as its value.
     *
     * @param base     lower-precedence headers (typically {@link ModelConfig#headersOrEmpty()})
     * @param override higher-precedence headers (typically per-request dynamic headers)
     * @return immutable merged map
     */
    public static Map<String, String> merge(Map<String, String> base, Map<String, String> override) {
        boolean baseEmpty = base == null || base.isEmpty();
        boolean overrideEmpty = override == null || override.isEmpty();
        if (baseEmpty && overrideEmpty) {
            return Map.of();
        }
        Map<String, Entry> canonical = new LinkedHashMap<>();
        if (!baseEmpty) {
            putAll(canonical, base);
        }
        if (!overrideEmpty) {
            putAll(canonical, override);
        }
        if (canonical.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>(canonical.size());
        for (Entry entry : canonical.values()) {
            result.put(entry.name(), entry.value());
        }
        return Collections.unmodifiableMap(result);
    }

    public static void validate(String name, String value) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("HTTP header name must not be blank");
        }
        String trimmed = getTrimmed(name, value);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == 0) {
                throw new IllegalArgumentException("HTTP header value contains illegal control character: " + trimmed);
            }
        }
    }

    private static String getTrimmed(String name, String value) {
        String trimmed = name.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            if (!isTokenChar(trimmed.charAt(i))) {
                throw new IllegalArgumentException("Invalid HTTP header name: " + trimmed);
            }
        }
        if (RESERVED_HEADERS.contains(trimmed.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Reserved HTTP header cannot be configured: " + trimmed);
        }
        if (value == null) {
            throw new IllegalArgumentException("HTTP header value must not be null: " + trimmed);
        }
        return trimmed;
    }

    private static void putAll(Map<String, Entry> target, Map<String, String> source) {
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String rawName = entry.getKey();
            String value = entry.getValue();
            validate(rawName, value);
            String name = rawName.trim();
            String key = name.toLowerCase(Locale.ROOT);
            target.put(key, new Entry(name, value));
        }
    }

    /** RFC 9110 / RFC 7230 token characters allowed in HTTP field-name. */
    private static boolean isTokenChar(char c) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
            return true;
        }
        return switch (c) {
            case '!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_', '`', '|', '~' -> true;
            default -> false;
        };
    }

    private record Entry(String name, String value) {
    }
}
