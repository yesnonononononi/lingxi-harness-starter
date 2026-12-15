package com.summit.core.runtime.loop;

/**
 * Summary of how an execution's message list changed during a single loop round,
 * exposed to {@link LoopInterceptor#onLoopEnd(LoopContext)} listeners.
 *
 * @param kind               how the message list mutated during the round
 * @param messagesGeneration value of {@code Execution.getMessagesGeneration()} when the delta is read
 * @param fromIndex          starting index of messages added in this round when {@code kind == APPENDED},
 *                           {@code 0} when {@code REWRITTEN}, or {@code messageCount} when {@code NONE}
 * @param messageCount       total message count on the execution at the moment {@code onLoopEnd} reads the delta
 */
public record RoundContextDelta(
        Kind kind,
        long messagesGeneration,
        int fromIndex,
        int messageCount
) {
    /**
     * Classification of message list changes observed over a single round.
     */
    public enum Kind {
        /** No new messages were appended and the list was not replaced. */
        NONE,
        /** Messages were only appended to the tail without replacing the prior list. */
        APPENDED,
        /** The message list was replaced or truncated via non-append operations. */
        REWRITTEN
    }

    /**
     * Creates a delta indicating no message list mutation occurred during the round.
     *
     * @param messagesGeneration current replacement generation
     * @param messageCount       current message count
     * @return a {@link Kind#NONE} delta
     */
    public static RoundContextDelta none(long messagesGeneration, int messageCount) {
        return new RoundContextDelta(Kind.NONE, messagesGeneration, messageCount, messageCount);
    }

    /**
     * Creates a delta indicating only tail messages were appended during the round.
     *
     * @param messagesGeneration current replacement generation
     * @param fromIndex          start index of the newly appended messages
     * @param messageCount       current message count after appending
     * @return an {@link Kind#APPENDED} delta
     */
    public static RoundContextDelta appended(long messagesGeneration, int fromIndex, int messageCount) {
        return new RoundContextDelta(Kind.APPENDED, messagesGeneration, fromIndex, messageCount);
    }

    /**
     * Creates a delta indicating the message list was replaced or truncated during the round.
     *
     * @param messagesGeneration current replacement generation
     * @param messageCount       current message count after replacement
     * @return a {@link Kind#REWRITTEN} delta
     */
    public static RoundContextDelta rewritten(long messagesGeneration, int messageCount) {
        return new RoundContextDelta(Kind.REWRITTEN, messagesGeneration, 0, messageCount);
    }
}
