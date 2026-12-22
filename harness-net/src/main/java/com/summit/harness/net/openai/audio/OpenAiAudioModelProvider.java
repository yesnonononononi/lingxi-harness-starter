package com.summit.harness.net.openai.audio;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.audio.AudioModel;

import java.net.http.HttpClient;
import java.util.Objects;

/**
 * Builds OpenAI audio models.
 *
 * <p>One provider serves both audio commands: speech synthesis and transcription are two shapes over
 * the same interface, so declaring one model type is enough. The command type, not the provider, is
 * what tells the two apart.</p>
 */
public final class OpenAiAudioModelProvider implements ModelProvider<AudioModelConfig, AudioModel> {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public OpenAiAudioModelProvider(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = Objects.requireNonNull(httpClient, "HTTP client is required");
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper is required");
    }

    @Override
    public ModelProtocol protocol() {
        return ModelProtocol.OPENAI;
    }

    @Override
    public Class<AudioModelConfig> configType() {
        return AudioModelConfig.class;
    }

    @Override
    public Class<AudioModel> modelType() {
        return AudioModel.class;
    }

    @Override
    public AudioModel create(AudioModelConfig config) {
        return new DefaultAudioModel(httpClient, objectMapper, config);
    }
}
