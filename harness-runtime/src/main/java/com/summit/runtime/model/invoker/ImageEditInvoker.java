package com.summit.runtime.model.invoker;

import com.summit.core.agent.Image;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.model.image.ImageModel;
import lombok.AllArgsConstructor;

import java.util.List;

/**
 * Edits reference images under the same retry, interruption and usage rules as every other call.
 *
 * <p>The command carries a list so one reference and several references are the same request; which
 * of the interface's overloads answers it is decided here, because the mask and the count are what
 * the three overloads differ by.</p>
 */
@AllArgsConstructor
public class ImageEditInvoker extends ChatResponseInvoker<ImageEditCommand> {

    private final ImageModel imageModel;

    @Override
    protected ChatResponseEntity call(ImageEditCommand command) {
        List<Image> images = command.images();
        Image mask = command.mask();
        String prompt = command.prompt();
        ImageGenerationOptions options = command.imageOptions();
        if (images.size() > 1) {
            return imageModel.editWithReferences(images, mask, prompt, options, command.requestHeaders());
        }
        Image image = images.getFirst();
        return mask == null ? imageModel.edit(image, prompt, options, command.requestHeaders())
                : imageModel.edit(image, mask, prompt, options, command.requestHeaders());
    }
}
