package com.summit.core.tool;

import com.summit.core.agent.Image;

/**
 * One image a tool produced for the model to see.
 *
 * <p>The caption is the only text the model gets about an injected image: it is rendered next to the
 * image in the user turn the runtime injects after the tool batch commits, so it must be short and
 * say what the image actually is. The tool already reported its own output through
 * {@code ToolExecuteResult#getToolOutput()} — repeating that text here would pay for it twice.</p>
 *
 * <p>The payload travels as {@link Image}: base64 data, or a URL when the model provider can fetch
 * it. Inside this framework a URL is the exception, not the rule — an application's own preview
 * endpoint is not reachable by the model provider, so tools normally hand over bytes.</p>
 */
public record ToolImage(Image image, String caption) {

    public ToolImage {
        if (image == null) {
            throw new IllegalArgumentException("image cannot be null");
        }
        caption = caption == null ? "" : caption.trim();
    }

    /** An image without a caption; the model still sees it, it just cannot tell what it is. */
    public static ToolImage of(Image image) {
        return new ToolImage(image, "");
    }

    public static ToolImage of(Image image, String caption) {
        return new ToolImage(image, caption);
    }

    /**
     * Whether this image carries anything the request layer can render.
     *
     * <p>The single place that answers "is this image usable": an image with neither base64 data nor
     * a URL cannot be sent, and every consumer — injection, de-duplication, degradation text — asks
     * here instead of testing the two fields itself.</p>
     */
    public boolean hasPayload() {
        String base64 = image.getBase64Data();
        return (base64 != null && !base64.isBlank()) || image.getUrl() != null;
    }
}
