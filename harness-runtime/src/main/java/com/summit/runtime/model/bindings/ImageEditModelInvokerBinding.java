package com.summit.runtime.model.bindings;

import com.summit.core.conf.VisionModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.image.ImageModel;
import com.summit.runtime.model.invoker.ImageEditInvoker;

/**
 * Edits images through an {@link ImageModel}.
 *
 * <p>The second binding the image interface carries: generation and editing differ in the command a
 * caller assembles, so they are two bindings rather than two branches in one invoker.</p>
 */
public final class ImageEditModelInvokerBinding
        implements ModelInvokerBinding<VisionModelConfig, ImageModel, ImageEditCommand, ChatResponseEntity> {

    @Override
    public Class<ImageEditCommand> commandType() {
        return ImageEditCommand.class;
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
    public ModelInvoker<ImageEditCommand, ChatResponseEntity> bind(ImageModel model) {
        return new ImageEditInvoker(model);
    }
}
