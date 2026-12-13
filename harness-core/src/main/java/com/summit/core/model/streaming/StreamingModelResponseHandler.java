package com.summit.core.model.streaming;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;

import java.util.concurrent.CompletableFuture;

/**
 * What a streaming invocation needs from the handler it hands to a model.
 *
 * <p>A provider only produces deltas, so it needs nothing beyond
 * {@link StreamingChatResponseHandler}. The runtime additionally owns the round that carries those
 * deltas — it waits for the terminal response, watches for a suspend or cancel request, and records
 * when the request was actually sent. Naming those facts here is what lets a command declare the
 * handler it requires, instead of the invoker guessing a concrete class from whatever it was
 * given.</p>
 */
public interface StreamingModelResponseHandler extends StreamingChatResponseHandler {

    /**
     * Records the instant the request is handed to the transport, so time-to-first-token has a start.
     * Called once per attempt, immediately before the model is invoked.
     */
    void markInvocationStart();

    /**
     * The response this stream resolves to; completed by {@link #onFinalResponse} and failed by
     * {@link #onError}.
     *
     * @return the pending response of the round
     */
    CompletableFuture<ChatResponseEntity> completion();

    /**
     * Observes a pending suspend or cancel request and stops the round when one is waiting.
     *
     * @return whether the round was interrupted, in which case the caller must not keep waiting
     */
    boolean interruptIfRequested();

    /**
     * Stops the round with the interruption the caller classified.
     *
     * @param kind why the round stopped
     */
    void interrupt(ExecutionInterruptedException.Kind kind);
}
