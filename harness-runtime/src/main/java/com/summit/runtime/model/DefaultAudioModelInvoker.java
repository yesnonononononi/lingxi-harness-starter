package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.audio.AudioModel;
import lombok.AllArgsConstructor;

import java.util.concurrent.TimeUnit;

/** Reads the round's text aloud through the audio channel, with the same identity and usage rules. */
@AllArgsConstructor
public class DefaultAudioModelInvoker extends AbstractInvoker {

    private final AudioModel audioModel;

    @Override
    protected ChatResponseEntity action(ModelChatCommand command) {
        long startNanos = System.nanoTime();
        UserMessageEntity user = UserPrompt.lastUserTurn(command, "Speech generation");
        String text = UserPrompt.requireText(user, "Speech generation");
        ChatResponseEntity response = audioModel.speech(text, command.chatRequest().getModalityOptions().audio());
        response.setMetrics(ResponseMetrics.nonStreaming(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)));
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), response.getTokenUsage());
        }
        response.setResponseId(command.responseId());
        return response;
    }
}
