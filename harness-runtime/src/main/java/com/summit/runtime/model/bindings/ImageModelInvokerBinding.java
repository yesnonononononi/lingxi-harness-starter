package com.summit.runtime.model.bindings;

import com.summit.core.conf.VisionModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.image.ImageModel;
import com.summit.runtime.model.invoker.ImageInvoker;

/** Generates images through an {@link ImageModel}. */
public final class ImageModelInvokerBinding
        implements ModelInvokerBinding<VisionModelConfig, ImageModel, ImageCommand, ChatResponseEntity> {

    @Override
    public Class<ImageCommand> commandType() {
        return ImageCommand.class;
    }

    @Override
    public Class<ImageModel> modelType() {
        return ImageModel.class;
    }

    @Override
    public Class<VisionModelConfig> configType() {
        return VisionModelConfig.class;
    }

    @Override
    public ModelInvoker<ImageCommand, ChatResponseEntity> bind(ImageModel model) {
        return new ImageInvoker(model);
    }
}
