package com.summit.core.conversation.message;


import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.summit.core.agent.Image;
import com.summit.core.conversation.message.content.Content;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.conversation.message.content.TextContent;
import lombok.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ToString
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Getter
@JsonIgnoreProperties(value = "type", allowGetters = true)
public class UserMessageEntity implements Message{
    public static final String COMPACT = "COMPACT";
    public static final String CONTEXT_CONTRACT = "CONTEXT_CONTRACT";
    /**
     * Marks a turn the runtime injected on behalf of a tool, carrying the images of its result.
     *
     * <p>Never authored by the user: it exists because a tool message cannot carry pixels on any
     * provider, so the runtime has to deliver them as a user turn of its own.
     */
    public static final String TOOL_IMAGE = "TOOL_IMAGE";

    private List<Content> content;
    @Builder.Default
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private Map<String, Boolean> attrs = Map.of();
    @Builder.Default
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private List<ContextSectionMark> contextSections = List.of();
    private final MessageType type = MessageType.USER;

    public UserMessageEntity(List<Content> content) {
        this();
        this.content = content;
    }

    public UserMessageEntity markContextContract(){
        return markRuntimeAuthored(CONTEXT_CONTRACT);
    }

    public UserMessageEntity markPendingCompaction() {
        return markRuntimeAuthored(COMPACT);
    }

    /**
     * Records that the runtime, not the user, wrote this turn.
     *
     * <p>One entry point for every runtime marker: the stored value is the marker's own state, not a
     * flag of its own, so a marker added later cannot be spelled differently from these two. A turn
     * without any marker is what the user actually said.</p>
     *
     * @param kind one of {@link #COMPACT}, {@link #CONTEXT_CONTRACT}, {@link #TOOL_IMAGE}
     */
    public UserMessageEntity markRuntimeAuthored(String kind) {
        Map<String, Boolean> updated = attrs == null ? new HashMap<>() : new HashMap<>(attrs);
        updated.putIfAbsent(kind, false);
        attrs = updated;
        return this;
    }

    public boolean hasCompactionMarker() {
        return hasMarker(COMPACT);
    }

    public boolean hasContextContract() {
        return hasMarker(CONTEXT_CONTRACT);
    }

    /**
     * Whether the runtime wrote this turn rather than the user.
     *
     * <p>The single judgement consumers ask: a turn is runtime-authored when it carries any of the
     * runtime's markers — the compaction prompt, this round's rendered dynamic context, or the images
     * injected on behalf of a tool result. Searching the history for "the last thing the user said"
     * must skip all of them; listing markers at each call site is how a newly added marker gets
     * mistaken for a real question (and silently summarized away).</p>
     */
    public boolean runtimeAuthored() {
        return hasCompactionMarker() || hasContextContract() || hasMarker(TOOL_IMAGE);
    }

    /**
     * Conversational counterpart of {@link #runtimeAuthored()}: this turn is what the user said.
     *
     * <p>Deliberately not named {@code isXxx}: the snapshot mapper treats every {@code get}/{@code is}
     * accessor as a property, so a bean-style name would be written into every stored execution and
     * break the versions that read it.</p>
     */
    public boolean authoredByUser() {
        return !runtimeAuthored();
    }

    private boolean hasMarker(String kind) {
        return attrs != null && attrs.containsKey(kind);
    }

    public UserMessageEntity withContextSections(List<ContextSectionMark> marks) {
        this.contextSections = marks == null ? List.of() : List.copyOf(marks);
        return this;
    }

    public List<ContextSectionMark> contextSections() {
        return contextSections == null ? List.of() : contextSections;
    }

    /** A later assistant reply permits removal on a subsequent compaction. */
    public UserMessageEntity retainForCompaction(boolean hasLaterAssistantReply) {
        if (!hasCompactionMarker()) return this;
        if (Boolean.TRUE.equals(attrs.get(COMPACT))) return null;
        if (!hasLaterAssistantReply) return this;

        Map<String, Boolean> updated = new HashMap<>(attrs);
        updated.put(COMPACT, true);
        return UserMessageEntity.builder()
                .content(content)
                .attrs(updated)
                .contextSections(contextSections())
                .build();
    }

    @Override
    public String text() {
        for (Content c : content) {
            if(c instanceof TextContent t){
                return t.getText();
            }
        }
        return "";
    }
    @Override
    public MessageType type() {
        return this.type;
    }

    /**
     * A user turn carrying text and images.
     *
     * <p>A blank text adds no {@link TextContent}: the block says nothing to the model, and the two
     * protocol adapters disagree about it — the Anthropic one drops blank text blocks while the
     * OpenAI one would send {@code {"type":"text","text":""}} as written. A turn with neither
     * text nor image still keeps its single text block, so this factory never returns an empty
     * content list.</p>
     */
    public static UserMessageEntity from(@NonNull String text, @NonNull List<Image> images){
        List<Content> contents = new ArrayList<>(images.size() + 1);
        if (images.isEmpty() || !text.isBlank()) {
            contents.add(TextContent.from(text));
        }
        contents.addAll(images.stream().map(ImageContent::from).toList());
        return UserMessageEntity.builder()
                .content(contents)
                .build();
    }

    public static UserMessageEntity from(@NonNull Image image){
        return UserMessageEntity.builder()
                .content(new ArrayList<>(List.of(ImageContent.from(image))))
                .build();
    }

    public static  UserMessageEntity from(@NonNull String text){
        return UserMessageEntity.builder()
                .content(new ArrayList<>(List.of(TextContent.from(text))))
                .build();
    }
}
