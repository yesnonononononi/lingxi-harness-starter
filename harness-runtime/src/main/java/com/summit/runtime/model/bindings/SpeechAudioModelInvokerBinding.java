package com.summit.runtime.model.bindings;

import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.command.SpeechCommand;
import com.summit.runtime.model.invoker.SpeechInvoker;

/**
 * Reads text aloud through an {@link AudioModel}.
 *
 * <p>One of the two bindings an audio model carries: the same interface also transcribes, and the
 * command type is what tells the two apart.</p>
 */
public final class SpeechAudioModelInvokerBinding
        implements ModelInvokerBinding<AudioModelConfig, AudioModel, SpeechCommand, ChatResponseEntity> {

    @Override
    public Class<SpeechCommand> commandType() {
        return SpeechCommand.class;
    }

    @Override
    public Class<AudioModel> modelType() {
        return AudioModel.class;
    }

    @Override
    public Class<AudioModelConfig> configType() {
        return AudioModelConfig.class;
    }

    @Override
    public ModelInvoker<SpeechCommand, ChatResponseEntity> bind(AudioModel model) {
        return new SpeechInvoker(model);
    }
}
