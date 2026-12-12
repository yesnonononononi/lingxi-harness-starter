package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;

/**
 * Resolves the model and invocation mode for a single agent request.
 *
 * <p>Only the chat capability needs this: a request arrives with its configuration, and the
 * protocol plus the streaming flag say which of the two chat invokers drives it.</p>
 */
public interface RequestModelInvokerFactory {

    Selection select(ModelConfig config);

    record Selection(ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker,
                     boolean streaming, Boolean supportsVision) {

        /** Keeps call sites written before the vision capability was carried here on the same shape. */
        public Selection(ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker, boolean streaming) {
            this(invoker, streaming, null);
        }
    }
}
