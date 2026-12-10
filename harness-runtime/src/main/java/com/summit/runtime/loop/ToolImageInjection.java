package com.summit.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.agent.Image;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.Content;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.conversation.message.content.TextContent;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolImage;
import com.summit.runtime.agent.AgentConfig;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Delivers the images a tool produced to the model.
 *
 * <p>A tool message cannot carry pixels on any provider, so a tool only reports metadata and the
 * images have to arrive as a user turn. The turn is appended right after the tool batch commits:
 * that is the only moment the position is known — appending it earlier would place it before the
 * assistant message that requested the tools and break the tool-call pairing, while appending it a
 * round later would need a queue that survives suspension and checkpoints.</p>
 *
 * <p>Everything a solo implementation gets wrong is decided here once: one message per batch, the
 * round's image budget, de-duplication against what the model already sees, and a written line for
 * every image that was dropped. A silently missing image is worse than a missing tool: the model
 * answers from imagination instead of refusing.</p>
 */
@Slf4j
final class ToolImageInjection {

    /**
     * Hard limit of one image, counted the way {@link ImageWindowTrimmer} counts: base64 length, not
     * decoded bytes. Recomputing the decoded size would mean decoding a payload just to reject it.
     */
    private static final long MAX_IMAGE_BASE64_LENGTH = 8L * 1024 * 1024;

    private final AgentConfig.ImageWindow window;
    private final boolean modelVisionSupported;

    ToolImageInjection(AgentConfig.ImageWindow window, boolean modelVisionSupported) {
        this.window = window;
        this.modelVisionSupported = modelVisionSupported;
    }

    /**
     * Appends at most one user turn carrying this batch's images, or a text-only turn explaining why
     * none arrived.
     *
     * @param execution     the run whose context receives the turn
     * @param results       tool results of the round just committed
     * @param conversations the owner of the message list; the turn is appended through it so it
     *                      reaches the same list every other message does
     */
    void inject(Execution execution, List<ToolExecuteResult> results, ConversationManager conversations) {
        List<ToolImage> produced = producedImages(results);
        if (produced.isEmpty()) return;

        if (!modelVisionSupported) {
            int count = produced.size();
            append(execution, conversations, List.of(), List.of("- " + count
                    + " image(s): this model does not accept image input, nothing was injected;"
                    + " describe the result from the text output instead"));
            log.info("Tool images not injected: produced={}, visionSupported=false", count);
            return;
        }

        Set<String> visible = visiblePayloads(execution.getMessages());
        List<Image> injectable = new ArrayList<>(produced.size());
        List<String> lines = new ArrayList<>(produced.size());
        int repeats = 0;
        int unreadable = 0;
        int oversized = 0;
        int overLimit = 0;

        for (int index = 0; index < produced.size(); index++) {
            ToolImage candidate = produced.get(index);
            Image image = candidate.image();
            String label = labelOf(candidate, index);

            if (!candidate.hasPayload()) {
                unreadable++;
                lines.add("- " + label + ": no readable payload, not injected");
                continue;
            }
            if (base64Length(image) > MAX_IMAGE_BASE64_LENGTH) {
                oversized++;
                lines.add("- " + label + ": larger than " + (MAX_IMAGE_BASE64_LENGTH >> 20) + "MB, not injected");
                continue;
            }
            if (injectable.size() >= window.retainImages()) {
                // The budget is spent in call order: everything past the first N is dropped, so a
                // result list is trimmed from its tail instead of guessing which image matters.
                overLimit++;
                lines.add("- " + label + ": over this round's limit of " + window.retainImages()
                        + " images, not injected");
                continue;
            }
            if (!visible.add(payloadOf(image))) {
                repeats++;
                lines.add("- " + label + ": the same image is already in context, not repeated");
                continue;
            }
            injectable.add(image);
            lines.add("- " + label + " (image " + injectable.size() + ")");
        }

        append(execution, conversations, injectable, lines);
        log.info("Tool images: produced={}, injected={}, repeated={}, unreadable={}, oversized={}, overLimit={}",
                produced.size(), injectable.size(), repeats, unreadable, oversized, overLimit);
    }

    /**
     * Images of successful results only, in call order.
     *
     * <p>A failed result's images are dropped on purpose: the caller asked for something and got an
     * error, so showing half the payload would let the model believe the call partly worked.</p>
     */
    private static List<ToolImage> producedImages(List<ToolExecuteResult> results) {
        List<ToolImage> produced = new ArrayList<>();
        if (results == null) return produced;
        for (ToolExecuteResult result : results) {
            if (result == null || !result.isSuccess()) continue;
            produced.addAll(result.getImages());
        }
        return produced;
    }

    /** Payloads the model already sees, so a re-read of the same file is not paid for twice. */
    private static Set<String> visiblePayloads(List<Message> messages) {
        Set<String> payloads = new HashSet<>();
        if (messages == null) return payloads;
        for (Message message : messages) {
            if (!(message instanceof UserMessageEntity user) || user.getContent() == null) continue;
            for (Content content : user.getContent()) {
                if (content instanceof ImageContent image && image.getImage() != null) {
                    payloads.add(payloadOf(image.getImage()));
                }
            }
        }
        return payloads;
    }

    /**
     * Builds and appends the turn.
     *
     * <p>Marked {@link UserMessageEntity#TOOL_IMAGE}: it travels as a user turn because the protocol
     * leaves no other slot, but it is not something the user said, and every component that looks for
     * "the last thing the user said" has to skip it.</p>
     */
    private static void append(Execution execution, ConversationManager conversations,
                               List<Image> images, List<String> lines) {
        StringBuilder text = new StringBuilder(images.isEmpty()
                ? "Image results from the tool calls above:"
                : "Images from the tool calls above (they are not part of what the user wrote):");
        lines.forEach(line -> text.append('\n').append(line));

        List<Content> contents = new ArrayList<>(1 + images.size());
        contents.add(TextContent.from(text.toString()));
        images.forEach(image -> contents.add(ImageContent.from(image)));

        conversations.appendMessage(execution, UserMessageEntity.builder()
                .content(contents)
                .build()
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE));
    }

    private static String labelOf(ToolImage image, int index) {
        return image.caption().isEmpty() ? "image " + (index + 1) : image.caption();
    }

    /** The identity used for de-duplication: the bytes or the URL, never both at once. */
    private static String payloadOf(Image image) {
        String base64 = image.getBase64Data();
        // The payload itself, not a decorated copy: prefixing it would duplicate a string that can be
        // megabytes long, once per image, for the whole round. The base64 alphabet has no ':', so a
        // URL key can never collide with a payload key.
        if (base64 != null && !base64.isBlank()) return base64;
        return image.getUrl() == null ? "" : "url:" + image.getUrl();
    }

    private static long base64Length(Image image) {
        String base64 = image.getBase64Data();
        return base64 == null ? 0 : base64.length();
    }
}
