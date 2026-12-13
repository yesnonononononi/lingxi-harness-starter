package com.summit.runtime.model.bindings;

import com.summit.core.conf.AudioModelConfig;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.command.TranscriptionCommand;
import com.summit.runtime.model.invoker.TranscriptionInvoker;

/**
 * Transcribes audio through an {@link AudioModel}.
 *
 * <p>The second binding the same interface carries. It is a separate binding rather than a second
 * branch inside one invoker because the command and the result are different types: one invoker
 * class cannot implement both shapes.</p>
 */
public final class TranscriptionAudioModelInvokerBinding
        implements ModelInvokerBinding<AudioModelConfig, AudioModel, TranscriptionCommand, Transcription> {

    @Override
    public Class<TranscriptionCommand> commandType() {
        return TranscriptionCommand.class;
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
    public ModelInvoker<TranscriptionCommand, Transcription> bind(AudioModel model) {
        return new TranscriptionInvoker(model);
    }
}
