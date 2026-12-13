package com.summit.core.model.chat;

import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.Model;
import com.summit.core.model.streaming.StreamingChatResponseHandler;

/**
 * One chat model, reachable either synchronously or by streaming.
 *
 * <p>Both exits belong to the same model on purpose: whether an invocation streams is a property of
 * the command that asks for it, not of the endpoint it reaches. Keeping them on one interface is what
 * lets a configuration serve a streaming conversation and a plain summarization without being built
 * twice.</p>
 *
 * <p>Streaming is the optional half. A provider that only speaks the plain endpoint leaves the
 * default in place, and a streaming invocation against it fails immediately instead of returning a
 * response nobody streamed. Implementations that do support it override both methods.</p>
 */
@FunctionalInterface
public interface ChatModel extends Model {

    /**
     * Streams one response, reporting deltas through the handler.
     *
     * @throws UnsupportedOperationException when this model only speaks the plain endpoint
     */
    default void chat(ChatRequestEntity request, StreamingChatResponseHandler handler) {
        throw new UnsupportedOperationException(
                getClass().getSimpleName() + " does not support streaming responses");
    }

    ChatResponseEntity chat(ChatRequestEntity request);
}
