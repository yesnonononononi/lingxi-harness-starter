package com.summit.core.conversation.event;

/**
 * Execution-level timing aggregate carried by the terminal events, the timing counterpart of
 * {@link TokenInfo}.
 *
 * <p>One execution may run several model rounds (a tool call between each). {@code modelMillis} sums
 * every round's wall clock — that is the compute actually spent on this turn. {@code firstTokenMillis}
 * is taken from the first round only: a turn's "time to first token" is what the user waits for, and
 * averaging later tool rounds would dilute it. {@code null} means no first token applied (a
 * non-streaming execution) and must be skipped by any average, never treated as zero.</p>
 *
 * <p>{@code generationMillis} sums each round's pure generation span (that round's output span minus
 * its own TTFT). Decode speed divides output tokens by this, so it must not be derived from
 * {@code modelMillis - firstTokenMillis}: with several rounds only one TTFT would be subtracted while
 * every round's TTFT is part of the wait, which quietly understates the rate.</p>
 */
public record ExecutionTiming(long modelMillis, Long firstTokenMillis, int roundCount,
                              long generationMillis) {
}
