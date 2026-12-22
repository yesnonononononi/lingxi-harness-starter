package com.summit.harness.net.anthropic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.chat.ChatModel;

import java.net.http.HttpClient;
import java.util.Objects;

/** Builds Anthropic chat models. Same transport axis as its OpenAI twin, different protocol. */
public final class AnthropicChatModelProvider implements ModelProvider<TextModelConfig, ChatModel> {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public AnthropicChatModelProvider(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = Objects.requireNonNull(httpClient, "HTTP client is required");
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper is required");
    }

    @Override
    public ModelProtocol protocol() {
        return ModelProtocol.ANTHROPIC;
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
        return new AnthropicChatModel(config, httpClient, objectMapper);
    }
}
