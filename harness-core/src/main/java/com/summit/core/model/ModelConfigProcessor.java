package com.summit.core.model;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.command.ModelCommand;

/**
 * One step a model configuration passes through before the gateway routes it.
 *
 * <p>Everything that completes a configuration belongs here rather than in each provider: the
 * gateway runs the chain once, in order, before it looks at the protocol, so no provider has to
 * repeat the same normalization and no caller can skip it.</p>
 *
 * <p>A processor returns the configuration it was given when it has nothing to add, and otherwise a
 * copy of the same family: the gateway casts the result back to the family the command declares, so a
 * processor that changed the family would fail there instead of building the wrong model.</p>
 */
public interface ModelConfigProcessor {

    /**
     * @param config      the configuration the caller is about to use
     * @param commandType what the caller is about to produce, which is how a processor knows which
     *                    operation the configuration is for
     * @return the configuration to route: the argument itself, or a completed copy of it
     */
    ModelConfig process(ModelConfig config, Class<? extends ModelCommand<?, ?>> commandType);
}
