package com.summit.core.model.audio;

import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelProvider;

public interface AudioModelProvider extends ModelProvider<AudioModel> {
    @Override
    AudioModel create(ModelConfig config);
}
