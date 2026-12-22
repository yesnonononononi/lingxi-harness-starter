package com.summit.harness.net.openai;

import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.chat.ChatModel;

import java.net.http.HttpClient;
import java.util.Objects;

/**
 * Builds OpenAI chat models.
 *
 * <p>A provider is the transport axis only: it states the protocol it speaks and the configuration
 * family it reads, and builds one client. Nothing here knows what a command or an invoker is, which
 * is why it can live in this module rather than in the assembly layer.</p>
 */
public final class OpenAiChatModelProvider implements ModelProvider<TextModelConfig, ChatModel> {

    private final ModelChatResolver resolver;
    private final HttpClient httpClient;

    public OpenAiChatModelProvider(ModelChatResolver resolver, HttpClient httpClient) {
        this.resolver = Objects.requireNonNull(resolver, "Chat resolver is required");
        this.httpClient = Objects.requireNonNull(httpClient, "HTTP client is required");
    }

    @Override
    public ModelProtocol protocol() {
        return ModelProtocol.OPENAI;
    }

    @Override
    public Class<TextModelConfig> configType() {
        return TextModelConfig.class;
    }

    @Override
    public Class<ChatModel> modelType() {
        return ChatModel.class;
    }

    @Override
    public ChatModel create(TextModelConfig config) {
        return new DefaultChatModel(config, resolver, httpClient);
    }
}
