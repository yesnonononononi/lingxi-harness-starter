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
        this.execution = Objects.requireNonNull(context.getLoopMessages().getExecution(),
                "loopMessages.execution");
        this.startGeneration = execution.getMessagesGeneration();
        this.startMessageCount = messageCount();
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
        long currentGeneration = execution.getMessagesGeneration();
        int currentCount = messageCount();
        if (currentGeneration != startGeneration || currentCount < startMessageCount) {
            return RoundContextDelta.rewritten(currentGeneration, currentCount);
        }
        if (currentCount > startMessageCount) {
            return RoundContextDelta.appended(currentGeneration, startMessageCount, currentCount);
        }
        return RoundContextDelta.none(currentGeneration, currentCount);
    }

    private int messageCount() {
        List<Message> messages = execution.getMessages();
        return messages == null ? 0 : messages.size();
    }
}
