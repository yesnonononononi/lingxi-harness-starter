package com.summit.runtime.model;

import com.summit.core.agent.Image;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.model.image.ImageModel;
import com.summit.runtime.model.invoker.ImageEditInvoker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Image editing is one invocation whatever number of reference images it starts from.
 *
 * <p>Which overload answers the command is decided by the command's own content — the count of images
 * and whether a mask was stated — so these cases pin each of the three shapes, and pin that a command
 * without an image cannot be built at all.</p>
 */
class ImageEditInvocationTest {

    private final ChatResponseEntity response = ChatResponseEntity.builder()
            .aiMessageEntity(AiMessageEntity.builder().toolCalls(List.of()).build())
            .tokenUsage(TokenUsageEntity.of(20, 10, 10)).build();

    @Test
    void aCommandWithoutAReferenceImageIsRejectedBeforeItReachesAModel() {
        assertThrows(IllegalArgumentException.class, () -> ImageEditCommand.builder().prompt("polish").build());
        assertThrows(IllegalArgumentException.class,
                () -> ImageEditCommand.builder().prompt("polish").images(List.of()).build());
    }

    @Test
    void oneImageWithoutAMaskTakesTheUnmaskedOverload() throws Exception {
        Image source = Image.from("aW1hZ2U=");
        AtomicReference<String> called = new AtomicReference<>();

        invoke(new ImageModel() {
            public ChatResponseEntity generate(String prompt) {
                throw new AssertionError("editing must not generate");
            }

            public ChatResponseEntity edit(Image image, String prompt, ImageGenerationOptions options) {
                assertSame(source, image);
                assertEquals("polish", prompt);
                called.set("unmasked");
                return response;
            }
        }, ImageEditCommand.builder().prompt("polish").images(List.of(source)).build());

        assertEquals("unmasked", called.get());
    }

    @Test
    void oneImageWithAMaskTakesTheMaskedOverload() throws Exception {
        Image source = Image.from("aW1hZ2U=");
        Image mask = Image.from("bWFzaw==");
        AtomicReference<String> called = new AtomicReference<>();

        invoke(new ImageModel() {
            public ChatResponseEntity generate(String prompt) {
                throw new AssertionError("editing must not generate");
            }

            public ChatResponseEntity edit(Image image, Image maskArg, String prompt, ImageGenerationOptions options) {
                assertSame(source, image);
                assertSame(mask, maskArg);
                assertEquals("polish", prompt);
                called.set("masked");
                return response;
            }
        }, ImageEditCommand.builder().prompt("polish").images(List.of(source)).mask(mask).build());

        assertEquals("masked", called.get());
    }

    @Test
    void severalImagesTakeTheReferenceOverloadAndKeepTheirOrderAndOptions() throws Exception {
        Image first = Image.from("YQ==");
        Image second = Image.from("Yg==");
        Image mask = Image.from("bWFzaw==");
        ImageGenerationOptions options = new ImageGenerationOptions("1024x1024", "high", 1);
        ModelInvocationUsage usage = new ModelInvocationUsage();
        AtomicReference<List<Image>> references = new AtomicReference<>();

        ChatResponseEntity actual = new ImageEditInvoker(new ImageModel() {
            public ChatResponseEntity generate(String prompt) {
                throw new AssertionError("editing must not generate");
            }

            public ChatResponseEntity editWithReferences(List<Image> images, Image maskArg, String prompt,
                                                        ImageGenerationOptions optionsArg) {
                references.set(images);
                assertSame(mask, maskArg);
                assertEquals("polish", prompt);
                assertEquals(options, optionsArg);
                return response;
            }
        }).invoke(() -> ImageEditCommand.builder().responseId("400").invocationUsage(usage)
                .prompt("polish").images(List.of(first, second)).mask(mask).imageOptions(options).build());

        assertEquals(List.of(first, second), references.get());
        assertSame(response, actual);
        assertEquals("400", actual.getResponseId());
        assertEquals(20, usage.finish().getTotalTokens());
    }

    @Test
    void aReferencelessModelFailsLoudlyInsteadOfFallingBackToTheFirstImage() {
        Image first = Image.from("YQ==");
        Image second = Image.from("Yg==");

        assertThrows(UnsupportedOperationException.class,
                () -> invoke(new ImageModel() {
                    public ChatResponseEntity generate(String prompt) {
                        return response;
                    }
                }, ImageEditCommand.builder().prompt("polish").images(List.of(first, second)).build()));
    }

    private ChatResponseEntity invoke(ImageModel model, ImageEditCommand command) {
        try {
            return new ImageEditInvoker(model).invoke(() -> command);
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new AssertionError("Editing should not fail here", error);
        }
    }
}
