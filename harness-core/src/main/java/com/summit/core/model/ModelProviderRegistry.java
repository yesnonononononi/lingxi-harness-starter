package com.summit.core.model;


import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The providers of one capability, indexed by protocol.
 *
 * <p>Built once at startup and never mutated: there is no registration window, so two threads can
 * never observe a registry that is half-populated, and no instance can be told to forget a provider
 * another request is about to use.</p>
 *
 * @param <T> what the capability produces — a chat model, an image model, and so on
 */
public final class ModelProviderRegistry<T> {

    private final Map<ModelProtocol, ModelProvider<T>> providers;

    public ModelProviderRegistry(List<ModelProvider<T>> providers) {
        Objects.requireNonNull(providers, "Model providers are required");
        EnumMap<ModelProtocol, ModelProvider<T>> byProtocol = new EnumMap<>(ModelProtocol.class);
        for (ModelProvider<T> provider : providers) {
            Objects.requireNonNull(provider, "Model provider is required");
            ModelProvider<T> previous = byProtocol.putIfAbsent(provider.protocol(), provider);
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate model provider for protocol: " + provider.protocol()
                        + " (" + previous.getClass().getName() + " and " + provider.getClass().getName() + ")");
            }
        }
        this.providers = Map.copyOf(byProtocol);
    }

    public T create(ModelConfig config) {
        Objects.requireNonNull(config, "Model config is required");
        return get(config.getProtocol()).create(config);
    }

    public ModelProvider<T> get(ModelProtocol protocol) {
        ModelProvider<T> provider = protocol == null ? null : providers.get(protocol);
        if (provider == null) {
            throw new NoSuchModelProviderException("No model provider registered for protocol: " + protocol);
        }
        return provider;
    }

    public boolean contains(ModelProtocol protocol) {
        return protocol != null && providers.containsKey(protocol);
    }
}
