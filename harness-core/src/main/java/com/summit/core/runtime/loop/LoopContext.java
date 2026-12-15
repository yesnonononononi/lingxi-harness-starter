package com.summit.core.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.conversation.message.Message;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Execution identity and controlled message append operation for synchronous loop callbacks.
 */
@Data
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class LoopContext {

    private final LoopMessages loopMessages;
    private final ExecutionControlSignal signal;
    private final Supplier<Integer> consecutiveCompactTurns;
    private final Supplier<RoundContextDelta> roundContextDelta;
    // It will be put into context as the message of user
    private final Consumer<List<? extends Message>> appendMessage;
    private final CompactSummaryApplier compactSummaryApplier;

    /**
     * Tool failure counts of this run.
     *
     * <p>Per-run bookkeeping, exactly like the compaction streak above: created with the context,
     * discarded when the run ends, never persisted. Kept here rather than inside the loop so every
     * per-run counter has one owner and the guard that judges it reads live values instead of a
     * copy. Exposed read-only: writing is the loop's job.</p>
     */
    @Builder.Default
    private final ToolFailureLedger toolFailureLedger = new ToolFailureLedger();

    /** Consecutive failures of one tool in this run, or {@code 0} when it has none. */
    public int toolFailureStreak(String toolName) {
        return toolFailureLedger.errorStreak(toolName);
    }

    /** Refused tool calls accumulated in this run. */
    public int rejectedToolCalls() {
        return toolFailureLedger.rejectedCalls();
    }




    public static LoopContext withCompactionCounter(LoopMessages loopMessages,
                                                    ExecutionControlSignal signal,
                                                    IntSupplier counter,
                                                    CompactSummaryApplier compactSummaryApplier,
                                                    Consumer<List<? extends Message>> appendMessage
    ) {
        Objects.requireNonNull(counter, "counter");
        return LoopContext.builder()
                .loopMessages(loopMessages)
                .signal(signal)
                .appendMessage(appendMessage)
                .consecutiveCompactTurns(counter::getAsInt)
                .compactSummaryApplier(compactSummaryApplier)
                .build();
    }

    /**
     * Committed consecutive dedicated compaction rounds in this run. Updated before onLoopEnd;
     * a committed non-compaction round resets it. A resumed run starts at zero.
     */
    public Integer getConsecutiveCompactTurns() {
        return consecutiveCompactTurns == null ? null : consecutiveCompactTurns.get();
    }

    /**
     * Context mutation summary for the round exiting through {@code onLoopEnd}, or {@code null}
     * outside {@code onLoopEnd} or when constructed without a loop runner.
     */
    public RoundContextDelta getRoundContextDelta() {
        return roundContextDelta == null ? null : roundContextDelta.get();
    }

    /**
     * The round this callback belongs to, counted from 0 across all resumes of the execution.
     *
     * <p>Derived rather than stored: the context is built once outside the loop and handed to every
     * hook unchanged, so any copy taken here would freeze the first round's value. The attempt
     * counter on {@link Execution} is already the live number — it is what
     * {@link RuntimeBoundaryChecker} judges the run against — so reading it keeps the two views of
     * "how far has this run got" from drifting apart.</p>
     */
    public int loopCount() {
        return loopMessages.getExecution().getModelAttempts();
    }

    /**
     * Call only on the execution thread during a callback; do not retain for async mutation.
     */
    public void appendMessage(List<? extends Message> messages) {
        appendMessage.accept(messages);
    }
}
