package com.summit.core.model;

import com.summit.core.conf.ModelConfig;

/** Resolves the model and invocation mode for a single agent request. */
public interface RequestModelInvokerFactory {
    Selection select(String providerName);

    Selection select(ModelConfig config);

    record Selection(String providerName, ModelInvoker invoker, boolean streaming, Boolean supportsVision) {

        /** Keeps call sites written before the vision capability was carried here on the same shape. */
        public Selection(String providerName, ModelInvoker invoker, boolean streaming) {
            this(providerName, invoker, streaming, null);
        }
    }
}
