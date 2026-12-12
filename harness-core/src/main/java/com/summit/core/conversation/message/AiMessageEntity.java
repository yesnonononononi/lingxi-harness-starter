package com.summit.core.conversation.message;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.summit.core.agent.Audio;
import com.summit.core.agent.GeneratedAttachments;
import com.summit.core.agent.Image;
import com.summit.core.conversation.api.ToolCallRequest;
import lombok.*;

import java.util.List;
import java.util.Map;

@Builder
@ToString
@NoArgsConstructor
@AllArgsConstructor
@Getter
@Setter
@JsonIgnoreProperties(value = "type", allowGetters = true)
public class AiMessageEntity implements Message{
    private String text;
    private String thinking;
    private List<ToolCallRequest> toolCalls;
    /** Provider protocol data required to replay the assistant message, including thinking signatures. */
    @Builder.Default
    private Map<String, Object> attributes = Map.of();
    /** Generated output, preserved independently of text and provider metadata. */
    @Builder.Default
    private GeneratedAttachments attachments = GeneratedAttachments.EMPTY;
    private final MessageType type = MessageType.AI;

    public AiMessageEntity(String text, String thinking, List<ToolCallRequest> toolCalls) {
        this(text, thinking, toolCalls, Map.of());
    }

    public AiMessageEntity(String text, String thinking, List<ToolCallRequest> toolCalls,
                           Map<String, Object> attributes) {
        this(text, thinking, toolCalls, attributes, GeneratedAttachments.EMPTY);
    }

    /** Null-safe view: a no-args instance keeps the default in Lombok's builder, not in the field. */
    public GeneratedAttachments getAttachments() {
        return attachments == null ? GeneratedAttachments.EMPTY : attachments;
    }

    /** Images of this message. */
    @JsonIgnore
    public List<Image> getImages() {
        return getAttachments().images();
    }

    /** Speech produced by this message. */
    @JsonIgnore
    public List<Audio> getAudios() {
        return getAttachments().audios();
    }

    /** Replaces the images of this message, keeping any speech it already carries. */
    public void setImages(List<Image> images) {
        this.attachments = getAttachments().toBuilder().images(images).build();
    }

    /**
     * Reads the pre-attachment snapshot shape, where images were a field of their own.
     *
     * <p>Write-only on purpose: new snapshots store {@link #attachments} only, but an execution
     * persisted by an earlier version must still restore its images after an upgrade.</p>
     */
    @JsonProperty("images")
    private void readLegacyImages(List<Image> legacy) {
        if (legacy == null || legacy.isEmpty()) return;
        this.attachments = getAttachments().toBuilder().images(legacy).build();
    }

    @Override
    public String text() {
        return this.text;
    }

    @Override
    public MessageType type() {
        return this.type;
    }


}
