package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.image.ImageModel;
import lombok.AllArgsConstructor;

/** Image generation is a model invocation, with the same response identity and usage settlement. */
@AllArgsConstructor
public class DefaultImageModelInvoker extends AbstractInvoker {
    private final ImageModel imageModel;

    @Override
    protected ChatResponseEntity action(ModelChatCommand command) {
        UserMessageEntity user = UserPrompt.lastUserTurn(command, "Image generation");
        String prompt = UserPrompt.requireText(user, "Image generation");
        if (user.getContent().stream().anyMatch(ImageContent.class::isInstance)) {
            throw new IllegalArgumentException("This invocation supports text-to-image generation; image editing is not supported yet");
        }
        ChatResponseEntity response = imageModel.generate(prompt, command.chatRequest().getModalityOptions().image());
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), response.getTokenUsage());
        }
        response.setResponseId(command.responseId());
        return response;
    }
}
