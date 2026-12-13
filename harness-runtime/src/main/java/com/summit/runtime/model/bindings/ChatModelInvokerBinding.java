package com.summit.runtime.model.bindings;

import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;

/** Drives a {@link ChatModel} with a chat command, whether that attempt streams or not. */
public final class ChatModelInvokerBinding
        implements ModelInvokerBinding<TextModelConfig, ChatModel, ModelChatCommand, ChatResponseEntity> {

    @Override
    public Class<ModelChatCommand> commandType() {
        return ModelChatCommand.class;
    }

    @Override
    public Class<ChatModel> modelType() {
        return ChatModel.class;
    }

    @Override
    public Class<TextModelConfig> configType() {
        return TextModelConfig.class;
    }

    @Override
    public ModelInvoker<ModelChatCommand, ChatResponseEntity> bind(ChatModel model) {
        return new DefaultChatModelInvoker(model);
    }
}
