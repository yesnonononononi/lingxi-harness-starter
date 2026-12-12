package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Selects and lazily creates provider strategies.
 *
 * <p>Selections are cached so that repeated requests reuse the same underlying model. The cache key
 * reflects what actually shapes the model instance:</p>
 * <ul>
 *   <li>{@link #select(String)} — keyed by provider name, and the model is built from the connection
 *       configuration that provider owns: its own for a media provider, the application's for chat.</li>
 *   <li>{@link #select(ModelConfig)} — keyed by the full request-level configuration fingerprint, so
 *       two requests carrying different {@code ModelConfig} values (even under the same provider
 *       name) each get their own model instance.</li>
 * </ul>
 *
 * <p>Channels are data, not code paths: chat and streaming are the loop's own two, and every media
 * modality arrives as a {@link ModelChannel}. A provider may serve exactly one channel; a name
 * registered twice is rejected rather than silently resolved by order.</p>
 */
public final class DefaultRequestModelInvokerFactory implements RequestModelInvokerFactory {
    private static final String PROVIDER_KEY_PREFIX = "provider:";

    // Keep a private snapshot: callers and providers may mutate their own ModelConfig instances.
    private record ConfigKey(ModelConfig snapshot) {
    }

    private final String defaultProvider;
    private final ModelConfig modelConfig;
    private final ModelProviderRegistry<ChatModel> chatProviders;
    private final ModelProviderRegistry<StreamingChatModel> streamingProviders;
    private final ModelChannels channels;
    private final Map<Object, Selection> selections = new ConcurrentHashMap<>();

    public DefaultRequestModelInvokerFactory(String defaultProvider, ModelConfig modelConfig,
                                             ModelProviderRegistry<ChatModel> chatProviders,
                                             ModelProviderRegistry<StreamingChatModel> streamingProviders) {
        this(defaultProvider, modelConfig, chatProviders, streamingProviders, ModelChannels.empty());
    }

    public DefaultRequestModelInvokerFactory(String defaultProvider, ModelConfig modelConfig,
                                             ModelProviderRegistry<ChatModel> chatProviders,
                                             ModelProviderRegistry<StreamingChatModel> streamingProviders,
                                             ModelChannels channels) {
        this.defaultProvider = defaultProvider == null || defaultProvider.isBlank()
                ? "default" : defaultProvider.trim();
        this.modelConfig = modelConfig;
        this.chatProviders = Objects.requireNonNull(chatProviders, "chat providers");
        this.streamingProviders = Objects.requireNonNull(streamingProviders, "streaming providers");
        this.channels = channels == null ? ModelChannels.empty() : channels;
    }

    @Override
    public Selection select(String providerName) {
        String name = name(providerName);
        return selections.computeIfAbsent(PROVIDER_KEY_PREFIX + name, key -> createSelection(name));
    }

    @Override
    public Selection select(ModelConfig config) {
        Objects.requireNonNull(config, "model config");
        String name = name(config.getProvider());
        ConfigKey key = new ConfigKey(config.toBuilder().provider(name).build());
        return selections.computeIfAbsent(key,
                ignored -> getSelection(name, key.snapshot().toBuilder().build()));
    }

    private Selection createSelection(String name) {
        ModelConfig defaults = channels.configOf(name);
        return getSelection(name, (defaults == null ? modelConfig : defaults).toBuilder().provider(name).build());
    }

    private String name(String providerName) {
        return providerName == null || providerName.isBlank()
                ? defaultProvider : providerName.trim();
    }

    private RequestModelInvokerFactory.Selection getSelection(String name, ModelConfig modelConfig) {
        boolean chat = chatProviders.contains(name);
        boolean streaming = streamingProviders.contains(name);
        List<ModelChannel<?>> serving = channels.media().stream().filter(channel -> channel.serves(name)).toList();
        if ((chat ? 1 : 0) + (streaming ? 1 : 0) + serving.size() > 1) {
            throw new IllegalArgumentException("Ambiguous model provider registered in multiple channels: " + name);
        }
        if (!serving.isEmpty()) {
            return new Selection(name, serving.getFirst().invokerFor(modelConfig), false, modelConfig.visionSupported());
        }
        if (streaming) {
            StreamingChatModel model = streamingProviders.create(modelConfig);
            return new Selection(name, new DefaultStreamingModelInvoker(model), true, modelConfig.visionSupported());
        }
        if (chat) {
            ChatModel model = chatProviders.create(modelConfig);
            return new Selection(name, new DefaultChatModelInvoker(model), false, modelConfig.visionSupported());
        }
        throw new NoSuchModelProviderException("No such model provider: " + name);
    }
}
