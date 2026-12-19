package com.summit.core.model.command;

import com.summit.core.agent.Image;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import lombok.Builder;

import java.util.List;
import java.util.Map;

/**
 * One image edit: the reference images, an optional mask, the prompt that says what to change.
 *
 * <p>Separate from {@link ImageCommand} because the two are different operations on the same model
 * interface, and the command type is what routes them: generation reads a prompt only, editing also
 * reads the pixels it starts from. A model that can generate always can edit or it cannot, but the
 * request a caller has to assemble is not the same, so one command cannot carry both.</p>
 */
@Builder
public record ImageEditCommand(
        String executionId,
        String responseId,
        List<Image> images,
        Image mask,
        String prompt,
        ImageGenerationOptions imageOptions,
        ExecutionControlSignal signal,
        RuntimeEventPublisher runtimeEventPublisher,
        ModelRetryConfig retryConfig,
        ModelInvocationUsage invocationUsage,
        Runnable beforeAttempt,
        Map<String, Object> eventMetaData,
        Map<String, String> requestHeaders
) implements ModelCommand<VisionModelConfig, ChatResponseEntity> {

    public ImageEditCommand {
        eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
        requestHeaders = com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
        images = images == null ? List.of() : List.copyOf(images);
        if (images.isEmpty()) {
            throw new IllegalArgumentException("Image editing requires at least one reference image");
        }
    }
}
