package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.model.image.ImageModel;
import com.summit.runtime.model.invoker.ImageInvoker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Image generation is its own invocation: one prompt in, one round of attachments out. */
class ImageModelInvocationTest {

    private final AtomicReference<ImageGenerationOptions> requested = new AtomicReference<>();

    @Test
    void theCommandPromptAndItsOptionsReachTheModelAndUsageIsSettledUnderTheResponseIdentity() throws Exception {
        ImageGenerationOptions options = new ImageGenerationOptions("1536x1024", "high", 2);
        ModelInvocationUsage usage = new ModelInvocationUsage();

        ChatResponseEntity response = new ImageInvoker(new ImageModel() {
            public ChatResponseEntity generate(String prompt) {
                throw new AssertionError("per-call specifications must not be dropped");
            }

            public ChatResponseEntity generate(String prompt, ImageGenerationOptions overrides) {
                assertEquals("draw a boat", prompt);
                requested.set(overrides);
                return ChatResponseEntity.builder()
                        .aiMessageEntity(AiMessageEntity.builder().toolCalls(List.of()).build())
                        .tokenUsage(TokenUsageEntity.of(95, 15, 80)).build();
            }
        }).invoke(() -> ImageCommand.builder().responseId("100").invocationUsage(usage)
                .prompt("draw a boat").imageOptions(options).build());

        assertEquals(options, requested.get());
        assertEquals("100", response.getResponseId());
        assertEquals(95, usage.finish().getTotalTokens());
    }
}
