package com.summit.core.model;

import com.summit.core.conf.ModelConfig;

/**
 * Builds one wire model for a given protocol and configuration family.
 *
 * <p>A provider is a transport fact only: it knows how to speak a protocol, and nothing about
 * invokers, retries or commands. That is what lets the implementations live next to the protocol
 * instead of inside the assembly layer.</p>
 *
 * @param <CF> the configuration family this implementation reads
 * @param <T>  the model interface it produces
 */
public interface ModelProvider<CF extends ModelConfig, T extends Model> {

    /** The protocol this implementation speaks. */
    ModelProtocol protocol();

    /** The configuration family this implementation accepts, stated exactly once. */
    Class<CF> configType();

    /** The model interface it produces; the transport axis' routing key. */
    Class<T> modelType();

    /** Builds the model. The caller has already checked that the configuration is of {@link #configType()}. */
    T create(CF config);
}
