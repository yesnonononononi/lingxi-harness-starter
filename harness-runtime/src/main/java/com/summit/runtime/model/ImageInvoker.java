package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.ImageCommand;
import com.summit.core.model.image.ImageModel;
import lombok.AllArgsConstructor;

/** Generates images from one prompt, under the same retry, interruption and usage rules as chat. */
@AllArgsConstructor
public class ImageInvoker extends AbstractInvoker<ImageCommand, ChatResponseEntity> {

    private final ImageModel imageModel;

    @Override
    protected ChatResponseEntity action(ImageCommand command) {
        ChatResponseEntity response = imageModel.generate(command.prompt(), command.imageOptions());
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), response.getTokenUsage());
        }
        response.setResponseId(command.responseId());
        return response;
    }
}
