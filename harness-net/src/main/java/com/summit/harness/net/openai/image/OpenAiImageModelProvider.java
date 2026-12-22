package com.summit.harness.net.openai.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.image.ImageModel;

import java.net.http.HttpClient;
import java.util.Objects;

/** Builds OpenAI image models. */
public final class OpenAiImageModelProvider implements ModelProvider<VisionModelConfig, ImageModel> {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public OpenAiImageModelProvider(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = Objects.requireNonNull(httpClient, "HTTP client is required");
        this.objectMapper = Objects.requireNonNull(objectMapper, "Object mapper is required");
    }

    @Override
    public ModelProtocol protocol() {
        return ModelProtocol.OPENAI;
    }

    @Override
    public Class<VisionModelConfig> configType() {
        return VisionModelConfig.class;
    }

    @Override
    public Class<ImageModel> modelType() {
        return ImageModel.class;
    }

    @Override
    public ImageModel create(VisionModelConfig config) {
        return new DefaultImageModel(httpClient, objectMapper, config);
    }
}
