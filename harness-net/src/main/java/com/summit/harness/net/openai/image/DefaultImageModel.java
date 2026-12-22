package com.summit.harness.net.openai.image;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.agent.Image;
import com.summit.core.conf.ImageOptions;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.conversation.token.ImageTokenUsage;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.model.image.ImageModel;
import lombok.RequiredArgsConstructor;
import com.summit.harness.net.openai.transport.MultipartBody;
import org.jspecify.annotations.NonNull;
import com.summit.harness.net.transport.ModelEndpoints;
import com.summit.harness.net.transport.ModelHttpRequests;
import com.summit.harness.net.transport.ProviderErrors;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@RequiredArgsConstructor
public class DefaultImageModel implements ImageModel {
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    private static final String LABEL = "Image";

    private final HttpClient httpClient;
    private final ObjectMapper mapper;
    private final VisionModelConfig modelConfig;

    @Override
    public ChatResponseEntity generate(String prompt) {
        return generate(prompt, ImageGenerationOptions.EMPTY);
    }

    @Override
    public ChatResponseEntity generate(String prompt, int n) {
        return generate(prompt, ImageGenerationOptions.builder().count(n).build());
    }

    @Override
    public ChatResponseEntity generate(String prompt, ImageGenerationOptions options) {
        return generate(prompt, options, java.util.Map.of());
    }

    @Override
    public ChatResponseEntity generate(String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        ImageRequest request = requestOf(prompt, options, false);
        try {
            return send("generations", "application/json",
                    HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(request)), requestHeaders);
        } catch (JsonProcessingException error) {
            throw new NonRetriableModelException("Cannot serialize openAi.image request", error);
        }
    }

    @Override
    public ChatResponseEntity edit(Image image, String prompt) {
        return edit(image, prompt, ImageGenerationOptions.EMPTY);
    }

    @Override
    public ChatResponseEntity edit(Image image, String prompt, ImageGenerationOptions options) {
        return edit(image, null, prompt, options, java.util.Map.of());
    }

    @Override
    public ChatResponseEntity edit(Image image, String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        return edit(image, null, prompt, options, requestHeaders);
    }

    @Override
    public ChatResponseEntity edit(Image image, Image mask, String prompt) {
        return edit(image, Objects.requireNonNull(mask, "mask"), prompt, ImageGenerationOptions.EMPTY);
    }

    @Override
    public ChatResponseEntity edit(Image image, Image mask, String prompt, ImageGenerationOptions options) {
        return editWithReferences(Collections.singletonList(image), mask, prompt, options, java.util.Map.of());
    }

    @Override
    public ChatResponseEntity edit(Image image, Image mask, String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        return editWithReferences(Collections.singletonList(image), mask, prompt, options, requestHeaders);
    }

    @Override
    public ChatResponseEntity editWithReferences(List<Image> images, Image mask, String prompt, ImageGenerationOptions options) {
        return editWithReferences(images, mask, prompt, options, java.util.Map.of());
    }

    @Override
    public ChatResponseEntity editWithReferences(List<Image> images, Image mask, String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (images == null || images.isEmpty()) {
            throw new NonRetriableModelException("Image editing requires at least one reference image", null);
        }
        ImageRequest request = requestOf(prompt, options, true);
        MultipartBody body = new MultipartBody()
                .text("model", request.getModel())
                .text("prompt", request.getPrompt())
                .text("size", request.getSize())
                .text("quality", request.getQuality())
                .text("background", request.getBackground())
                .text("output_format", request.getOutputFormat());
        String field = images.size() == 1 ? "image" : "image[]";
        for (Image image : images) {
            addImagePart(body, field, image);
        }
        if (mask != null) addImagePart(body, "mask", mask);
        MultipartBody.Body prepared = body.build();
        return send("edits", prepared.contentType(), prepared.publisher(), requestHeaders);
    }

    private ImageRequest requestOf(String prompt, ImageGenerationOptions options, boolean edit) {
        ImageGenerationOptions effective = generationOptionsOf(prompt, options, edit);
        if (edit && effective.count() != 1) {
            throw new UnsupportedOperationException("Image editing supports exactly one output openAi.image");
        }
        return ImageRequest.builder()
                .model(modelConfig.getModelName())
                .prompt(prompt)
                .n(effective.count())
                .size(effective.size())
                .quality(effective.quality())
                .background(effective.background())
                .outputFormat(effective.outputFormat())
                .build();
    }

    private @NonNull ImageGenerationOptions generationOptionsOf(String prompt, ImageGenerationOptions options, boolean edit) {
        if (nonBlank(prompt) == null) throw new NonRetriableModelException("Image prompt must be non-blank", null);

        ImageOptions imageOptions = modelConfig.getImageOptions();

        ImageGenerationOptions defaults = imageOptions == null ? ImageGenerationOptions.EMPTY
                : new ImageGenerationOptions(nonBlank(imageOptions.size()), nonBlank(imageOptions.quality()),
                        edit ? Integer.valueOf(1) : imageOptions.count());

        return Objects.requireNonNullElse(options, ImageGenerationOptions.EMPTY).withDefaults(defaults);
    }


    private ChatResponseEntity send(String operation, String contentType, HttpRequest.BodyPublisher body,
                                    java.util.Map<String, String> requestHeaders) {
        HttpRequest request = buildRequest(operation, contentType, body, requestHeaders);
        try {
            return toResponse(mapper.readValue(doSend(operation, request), ImageResponse.class));
        } catch (JsonProcessingException error) {
            throw new NonRetriableModelException("Invalid response for image " + operation, null);
        } catch (IOException error) {
            throw new RetriableModelException("Image " + operation + " transport failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new NonRetriableModelException("Image " + operation + " interrupted", error);
        }
    }

    private HttpRequest buildRequest(String operation, String contentType, HttpRequest.BodyPublisher body,
                                     java.util.Map<String, String> requestHeaders) {
        return ModelHttpRequests.post(modelConfig, ModelEndpoints.resolve(modelConfig, LABEL),
                        java.util.Map.of(), requestHeaders, DEFAULT_TIMEOUT)
                .setHeader("Content-Type", contentType)
                .POST(body).build();
    }

    private String doSend(String operation, HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        ProviderErrors.throwIfFailed(LABEL + " " + operation, response.statusCode(), response.body(), mapper, null);
        return response.body();
    }

    private ChatResponseEntity toResponse(ImageResponse response) {
        List<Image> images = response == null || response.getData() == null ? List.of() : response.getData().stream()
                .filter(Objects::nonNull)
                .filter(item -> nonBlank(item.getB64Json()) != null || item.getUrl() != null)
                .map(item -> {
                    String base64 = nonBlank(item.getB64Json());
                    return Image.builder().base64Data(base64).url(base64 == null ? item.getUrl() : null)
                            .mimeType(response.getOutputFormat() == null ? null : "image/" + response.getOutputFormat())
                            .revisedPrompt(item.getRevisedPrompt()).build();
                }).toList();
        if (images.isEmpty()) throw new NonRetriableModelException("Image response contained no images", null);

        return ChatResponseEntity.builder()
                .aiMessageEntity(AiMessageEntity.builder().attachments(GeneratedAttachments.ofImages(images)).toolCalls(List.of()).build())
                .meta(ChatResponseEntity.Meta.builder().attachments(GeneratedAttachments.ofImages(images))
                        .finishReason(ChatResponseEntity.FinishReason.OTHER).build())
                .tokenUsage(tokenUsageOf(response.getUsage()))
                .build();
    }

    private static TokenUsageEntity tokenUsageOf(ImageResponse.Usage usage) {
        if (usage == null) return TokenUsageEntity.empty();
        var input = usage.getInputTokenDetails();
        var output = usage.getOutputTokenDetails();
        return ImageTokenUsage.builder()
                .inputTokens(new TokenUsageEntity.InputTokens(usage.getInputTokens(), 0,
                        input == null ? 0 : input.getImageTokens(), input == null ? null : input.getTextTokens()))
                .outputTokens(new TokenUsageEntity.OutputTokens(usage.getOutputTokens(), 0,
                        output == null ? 0 : output.getImageTokens(), output == null ? null : output.getTextTokens()))
                .totalTokens(usage.getTotalTokens())
                .build();
    }

    private static void addImagePart(MultipartBody body, String name, Image image) {
        if (image == null || nonBlank(image.getBase64Data()) == null) {
            throw new NonRetriableModelException("Image editing requires base64 data for " + name, null);
        }
        String mimeType = image.mimeType().toLowerCase(Locale.ROOT);
        String extension = switch (mimeType) {
            case "image/png" -> ".png";
            case "image/jpeg", "image/jpg" -> ".jpg";
            case "image/webp" -> ".webp";
            default -> throw new NonRetriableModelException("Unsupported content type for " + name, null);
        };
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(image.getBase64Data());
        } catch (IllegalArgumentException error) {
            throw new NonRetriableModelException("Invalid base64 data for " + name, error);
        }
        body.file(name, name + extension, mimeType, bytes);
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
