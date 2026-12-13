package com.summit.core.model;

import com.summit.core.conf.ModelConfig;

/** Builds one capability's model for a given wire protocol. */
public interface ModelProvider<T extends Model> {

    /** The protocol this implementation speaks. One provider per protocol per capability. */
    ModelProtocol protocol();

    Capability contribute();

    T create(ModelConfig config);
}
