package com.summit.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.message.Message;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopInterceptorProcessor;
import com.summit.core.runtime.loop.RoundContextDelta;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Captures the execution's context markers at round entry and exposes the resulting
 * {@link RoundContextDelta} to {@code onLoopEnd} listeners before clearing it.
 *
 * <p>Uses resource cleanup to preserve a round failure when its end callback also fails.</p>
 */
final class LoopRoundScope implements AutoCloseable {
    private final LoopInterceptorProcessor interceptor;
    private final LoopContext context;
    private final Consumer<Supplier<RoundContextDelta>> deltaProviderSink;
    private final Execution execution;
    private final long startGeneration;
    private final int startMessageCount;

    LoopRoundScope(LoopInterceptorProcessor interceptor,
                   LoopContext context,
                   Consumer<Supplier<RoundContextDelta>> deltaProviderSink) {
        this.interceptor = Objects.requireNonNull(interceptor, "interceptor");
        this.context = Objects.requireNonNull(context, "context");
        this.deltaProviderSink = Objects.requireNonNull(deltaProviderSink, "deltaProviderSink");
        this.execution = context.getLoopMessages().getExecution();
        this.startGeneration = execution == null ? 0L : execution.getMessagesGeneration();
        this.startMessageCount = messageCount(execution);
        this.deltaProviderSink.accept(null);
    }

    @Override
    public void close() {
        deltaProviderSink.accept(this::computeDelta);
        try {
            interceptor.onLoopEnd(context);
        } finally {
            deltaProviderSink.accept(null);
        }
    }

    private RoundContextDelta computeDelta() {
        long currentGeneration = execution == null ? 0L : execution.getMessagesGeneration();
        int currentCount = messageCount(execution);
        if (currentGeneration != startGeneration || currentCount < startMessageCount) {
            return RoundContextDelta.rewritten(currentGeneration, currentCount);
        }
        if (currentCount > startMessageCount) {
            return RoundContextDelta.appended(currentGeneration, startMessageCount, currentCount);
        }
        return RoundContextDelta.none(currentGeneration, currentCount);
    }

    private static int messageCount(Execution execution) {
        if (execution == null) {
            return 0;
        }
        List<Message> messages = execution.getMessages();
        return messages == null ? 0 : messages.size();
    }
}
