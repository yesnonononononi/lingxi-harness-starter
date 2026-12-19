package com.summit.core.model.image;

import com.summit.core.agent.Image;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.Model;

import java.util.List;

/**
 * Text to Image generator model.
 */

@FunctionalInterface
public interface ImageModel extends Model {

    /**
     * Given a prompt, generate an image.
     * @param prompt The prompt to generate an image from.
     * @return The generated image Response.
     */
    ChatResponseEntity generate(String prompt);

    /** Generates images with per-call overrides. Older providers must not silently drop specifications. */
    default ChatResponseEntity generate(String prompt, ImageGenerationOptions options) {
        if (options == null || ImageGenerationOptions.EMPTY.equals(options)) return generate(prompt);
        if (options.size() != null || options.quality() != null || options.background() != null || options.outputFormat() != null) {
            throw new UnsupportedOperationException("Per-call image specifications are not supported");
        }
        return options.count() == 1 ? generate(prompt) : generate(prompt, options.count());
    }

    /**
     * Given a prompt, generate n images.
     *
     * <p>Not supported by all models; as explicit support is needed to generate <b>different</b>
     * images from the same prompt.
     *
     * @param prompt The prompt to generate images from.
     * @param n The number of images to generate.
     * @return The generated images Response.
     * @throws IllegalArgumentException if the operation is not supported.
     */
    default ChatResponseEntity generate(String prompt, int n) {
        throw new UnsupportedOperationException("Operation is not supported");
    }

    /**
     * Given an existing image, edit this image following the given prompt.
     *
     * @param image  The image to be edited.
     * @param prompt The prompt to edit the image.
     * @return The generated image Response.
     */
    default ChatResponseEntity edit(Image image, String prompt) {
        throw new UnsupportedOperationException("Operation is not supported");
    }

    /** Edits one image with per-call overrides; older providers must reject unsupported specifications. */
    default ChatResponseEntity edit(Image image, String prompt, ImageGenerationOptions options) {
        validateEditOptions(options);
        return edit(image, prompt);
    }

    /**
     * Given an existing image, edit this image following the given prompt and
     * apply the changes only to the part of the image specified by the given mask.
     *
     * @param image  The image to be edited.
     * @param mask   The image mask to apply to delimit the area to edit.
     * @param prompt The prompt to edit the image.
     * @return The generated image Response.
     */
    default ChatResponseEntity edit(Image image, Image mask, String prompt) {
        throw new UnsupportedOperationException("Operation is not supported");
    }

    /** Edits the masked area with the same per-call specification contract as unmasked edits. */
    default ChatResponseEntity edit(Image image, Image mask, String prompt, ImageGenerationOptions options) {
        validateEditOptions(options);
        return edit(image, mask, prompt);
    }

    /** Edits using ordered reference images. An optional mask applies to the first image. */
    default ChatResponseEntity editWithReferences(List<Image> images, Image mask, String prompt, ImageGenerationOptions options) {
        throw new UnsupportedOperationException("Multiple reference images are not supported");
    }

    /** Generates images with per-call overrides and dynamic request headers. */
    default ChatResponseEntity generate(String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return generate(prompt, options);
    }

    /** Edits one image with per-call overrides and dynamic request headers. */
    default ChatResponseEntity edit(Image image, String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return edit(image, prompt, options);
    }

    /** Edits the masked area with per-call overrides and dynamic request headers. */
    default ChatResponseEntity edit(Image image, Image mask, String prompt, ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return edit(image, mask, prompt, options);
    }

    /** Edits using ordered reference images with per-call dynamic request headers. */
    default ChatResponseEntity editWithReferences(List<Image> images, Image mask, String prompt,
                                                  ImageGenerationOptions options, java.util.Map<String, String> requestHeaders) {
        if (requestHeaders != null && !requestHeaders.isEmpty()) {
            throw new UnsupportedOperationException("Per-call request headers are not supported");
        }
        return editWithReferences(images, mask, prompt, options);
    }

    private static void validateEditOptions(ImageGenerationOptions options) {
        if (options != null && (options.size() != null || options.quality() != null || options.background() != null || options.outputFormat() != null
                || options.count() != null && options.count() != 1)) {
            throw new UnsupportedOperationException("Per-call image editing specifications are not supported");
        }
    }
}
