package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The registered providers, indexed by the protocol they speak and filtered by the capability they serve.
 *
 * <p>One protocol can serve several capabilities — a single endpoint family may generate text, images
 * and speech — so a request states both facts and the registry picks the one strategy that answers
 * both. Selection returns the strategy itself; nothing here guesses a capability on the caller's
 * behalf.</p>
 *
 * <p>Built once at startup and never mutated: each per-protocol list is copied, so two threads can
 * never observe a registry that is half-populated, and no instance can be told to forget a provider
 * another request is about to use. A protocol and capability served twice fails at construction,
 * because the second registration would silently shadow the first.</p>
 *
 * @param <T> what the registered strategies produce — a chat model, an image model, and so on
 */
public final class ModelProviderRegistry<T extends Model> {

    private final Map<ModelProtocol, List<ModelProvider<T>>> providers;

    public ModelProviderRegistry(List<ModelProvider<T>> providers) {
        Objects.requireNonNull(providers, "Model providers are required");

        EnumMap<ModelProtocol, List<ModelProvider<T>>> byProtocol = new EnumMap<>(ModelProtocol.class);
        for (ModelProvider<T> provider : providers) {
            Objects.requireNonNull(provider, "Model provider is required");
            ModelProtocol protocol = Objects.requireNonNull(provider.protocol(),
                    "A model provider must state its protocol");
            Capability capability = Objects.requireNonNull(provider.contribute(),
                    "A model provider must state its capability");

            List<ModelProvider<T>> sameProtocol = byProtocol.computeIfAbsent(protocol, key -> new ArrayList<>());
            for (ModelProvider<T> registered : sameProtocol) {
                if (registered.contribute().equals(capability)) {
                    throw new IllegalStateException("Two model providers serve protocol " + protocol
                            + " for capability " + capability + ": " + registered.getClass().getName()
                            + " and " + provider.getClass().getName());
                }
            }
            sameProtocol.add(provider);
        }

        EnumMap<ModelProtocol, List<ModelProvider<T>>> snapshot = new EnumMap<>(ModelProtocol.class);
        byProtocol.forEach((protocol, sameProtocol) -> snapshot.put(protocol, List.copyOf(sameProtocol)));
        this.providers = Map.copyOf(snapshot);
    }

    /**
     * The one strategy registered for this protocol and capability.
     *
     * @throws NoSuchModelProviderException when nothing serves that pair
     */
    public ModelProvider<T> select(ModelProtocol protocol, Capability capability){
        Objects.requireNonNull(capability, "A model capability is required to select a model provider");
        for (ModelProvider<T> provider : get(protocol)) {
            if (provider.contribute().equals(capability)) return provider;
        }
        throw new NoSuchModelProviderException("No model provider registered for protocol: " + protocol
                + ", capability: " + capability);
    }

    public T create(ModelConfig config) {
        Objects.requireNonNull(config, "Model config is required");
        List<ModelProvider<T>> candidates = get(config.getProtocol());
        if (candidates.size() != 1) {
            throw new IllegalStateException("Protocol " + config.getProtocol() + " serves " + candidates.size()
                    + " capabilities; select the provider by capability before creating a model");
        }
        return candidates.getFirst().create(config);
    }

    public List<ModelProvider<T>> get(ModelProtocol protocol) {
        List<ModelProvider<T>> provider = protocol == null ? null : providers.get(protocol);
        if (provider == null) {
            throw new NoSuchModelProviderException("No model provider registered for protocol: " + protocol);
        }
        return provider;
    }

    public boolean contains(ModelProtocol protocol) {
        return protocol != null && providers.containsKey(protocol);
    }
}
