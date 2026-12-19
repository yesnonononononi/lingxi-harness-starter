package com.summit.runtime.model.invoker;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.image.ImageModel;
import lombok.AllArgsConstructor;

/** Generates images from one prompt, under the same retry, interruption and usage rules as chat. */
@AllArgsConstructor
public class ImageInvoker extends ChatResponseInvoker<ImageCommand> {

    private final ImageModel imageModel;

    @Override
    protected ChatResponseEntity call(ImageCommand command) {
        return imageModel.generate(command.prompt(), command.imageOptions(), command.requestHeaders());
    }
}
