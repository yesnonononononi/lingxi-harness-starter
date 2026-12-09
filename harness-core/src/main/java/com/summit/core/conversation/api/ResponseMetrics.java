package com.summit.core.conversation.api;

/**
 * Timing facts of one model round, carried by the response so the per-round audit travels with
 * {@code AgentMessageEvent} instead of waiting for the terminal snapshot.
 *
 * <p>{@code firstTokenMillis} is {@code null} for a non-streaming call: there is no first token to
 * wait for, and reporting the whole call as "time to first token" would be a lie. {@code outputMillis}
 * always spans request-send to response-complete, so it bundles the wait and the generation together;
 * {@link #generationMillis()} extracts the generation span for callers that want decode speed.</p>
 */
public record ResponseMetrics(Long firstTokenMillis, long outputMillis, boolean streaming) {

    /** A blocking call: no first token to measure, the whole call is the output span. */
    public static ResponseMetrics nonStreaming(long outputMillis) {
        return new ResponseMetrics(null, outputMillis, false);
    }

    /** A streamed call: {@code firstTokenMillis} is request-send to first emitted token. */
    public static ResponseMetrics streaming(long firstTokenMillis, long outputMillis) {
        return new ResponseMetrics(firstTokenMillis, outputMillis, true);
    }

    /**
     * Pure generation span: first emitted token to completed response. A non-streaming call has no
     * first token, so its whole output span is the generation span.
     */
    public long generationMillis() {
        return firstTokenMillis == null ? outputMillis : Math.max(outputMillis - firstTokenMillis, 0);
    }

    /** Output tokens per second over the generation span; {@code 0} when the span is unknown. */
    public double tokenRate(int outputTokens) {
        long span = generationMillis();
        return span <= 0 ? 0d : outputTokens * 1000d / span;
    }
}
