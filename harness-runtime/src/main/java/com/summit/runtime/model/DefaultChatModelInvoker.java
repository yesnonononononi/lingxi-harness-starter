package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.chat.ChatModel;
import lombok.AllArgsConstructor;

import java.util.concurrent.TimeUnit;

@AllArgsConstructor
public class DefaultChatModelInvoker extends AbstractInvoker<ModelChatCommand, ChatResponseEntity> {
    private ChatModel chatModel;

    @Override
    protected ChatResponseEntity action(ModelChatCommand chatCommand) {
        long startNanos = System.nanoTime();
        ChatResponseEntity chatResponse = chatModel.chat(chatCommand.chatRequest());
        chatResponse.setMetrics(ResponseMetrics.nonStreaming(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)));
        if (chatCommand.invocationUsage() != null) {
            chatCommand.invocationUsage().recordUsage(chatCommand.responseId(), chatResponse.getTokenUsage());
        }
        chatResponse.setResponseId(chatCommand.responseId());
        return chatResponse;
    }




}
