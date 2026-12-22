package com.summit.harness.net.transport;

import com.summit.core.conf.ModelHeaders;

import java.net.http.HttpRequest;
import java.util.Map;

/**
 * Single transport choke point that applies static connection headers and per-request dynamic
 * headers to an outgoing {@link HttpRequest.Builder}.
 *
 * <p>Callers set protocol defaults ({@code Authorization}, {@code anthropic-version}, {@code Accept})
 * first, call {@link #apply} so custom headers can override them with case-insensitive precedence
 * ({@code dynamicHeaders} over {@code staticHeaders}), and set {@code Content-Type} last so body
 * framing is never clobbered.</p>
 */
public final class ModelHttpHeaders {

    private ModelHttpHeaders() {
    }

    public static void apply(HttpRequest.Builder builder,
                             Map<String, String> staticHeaders,
                             Map<String, String> dynamicHeaders) {
        Map<String, String> effective = ModelHeaders.merge(staticHeaders, dynamicHeaders);
        effective.forEach(builder::setHeader);
    }
}
