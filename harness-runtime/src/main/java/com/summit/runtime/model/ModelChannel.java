package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelProviderRegistry;

import java.util.function.Function;

/**
 * One media channel: the providers that serve it and how one of them becomes an invoker.
 *
 * <p>The factory holds a list of these instead of one branch per modality. A new kind of output is
 * one more channel — its own provider registry and its own invoker — and the selection code does not
 * change at all. Which modality a channel produces is not a fact it carries: the invoker it creates
 * builds that modality's attachments, and nothing else needs the label.</p>
 *
 * @param providers providers registered for it
 * @param invokers  wraps a created model into the invoker that drives one round
 */
public record ModelChannel<T>(ModelProviderRegistry<T> providers, Function<T, ModelInvoker> invokers) {

    public boolean serves(String providerName) {
        return providers.contains(providerName);
    }

    public ModelInvoker invokerFor(ModelConfig config) {
        return invokers.apply(providers.create(config));
    }
}
