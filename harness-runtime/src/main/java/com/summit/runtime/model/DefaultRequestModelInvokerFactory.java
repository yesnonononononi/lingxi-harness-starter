package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;

import java.util.Objects;

/**
 * Selects the chat invoker a request is driven by.
 *
 * <p>Two facts decide it, and both are stated by the request: the wire protocol picks the provider
 * implementation, and the streaming flag picks which invoker wraps it. Nothing is cached and nothing
 * is keyed by a name, so a changed configuration is honoured on the next request instead of being
 * shadowed by an entry created for an earlier one.</p>
 */
public final class DefaultRequestModelInvokerFactory implements RequestModelInvokerFactory {

    private final ModelProviderRegistry<ChatModel> chatProviders;
    private final ModelProviderRegistry<StreamingChatModel> streamingProviders;

    public DefaultRequestModelInvokerFactory(ModelProviderRegistry<ChatModel> chatProviders,
                                             ModelProviderRegistry<StreamingChatModel> streamingProviders) {
        this.chatProviders = Objects.requireNonNull(chatProviders, "chat providers");
        this.streamingProviders = Objects.requireNonNull(streamingProviders, "streaming providers");
    }

    @Override
    public Selection select(ModelConfig config) {
        Objects.requireNonNull(config, "model config");
        ModelProtocol protocol = Objects.requireNonNull(config.getProtocol(),
                "A model configuration must state its protocol: OPENAI or ANTHROPIC");
        if (config.isStream()) {
            StreamingChatModel model = streamingProviders.get(protocol).create(config);
            return new Selection(new DefaultStreamingModelInvoker(model), true, config.visionSupported());
        }
        ChatModel model = chatProviders.get(protocol).create(config);
        return new Selection(new DefaultChatModelInvoker(model), false, config.visionSupported());
    }
}
