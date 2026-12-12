package com.summit.runtime.model;

import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelChatCommand;

/**
 * Reads the prompt a media invoker works from.
 *
 * <p>Every media round turns the latest user turn into output, so the two failure texts ("no user
 * turn", "blank prompt") are written once instead of once per modality.</p>
 */
final class UserPrompt {

    private UserPrompt() {
    }

    static UserMessageEntity lastUserTurn(ModelChatCommand command, String label) {
        return command.chatRequest().getMessages().reversed().stream()
                .filter(UserMessageEntity.class::isInstance)
                .map(UserMessageEntity.class::cast).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(label + " requires a user prompt"));
    }

    static String requireText(UserMessageEntity user, String label) {
        String text = user.text();
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(label + " requires a non-blank user prompt");
        }
        return text;
    }
}
