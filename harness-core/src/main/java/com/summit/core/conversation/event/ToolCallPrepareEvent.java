package com.summit.core.conversation.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Map;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ToolCallPrepareEvent implements RuntimeEvent{
    private String executionId;
    private String toolCallId;
    private String agentId;
    private int index;
    private String responseId;
    private String toolName;
    private Map<String,Object> metaData;

    /**
     * One increment of the streamed arguments, not a snapshot: consumers append these chunks in
     * arrival order. The whole call arrives later with the round's final response.
     */
    private String partialArguments;

    /**
     * Start offset of {@link #partialArguments} inside the full argument text, in UTF-16 units.
     *
     * <p>Offsets are contiguous from zero, so a consumer can append blindly and still detect a
     * gap. {@code null} means the publisher did not track offsets (older producers).</p>
     */
    private Integer partialArgsOffset;
    private final Instant timestamp = Instant.now();
    @Override
    public String executionId() {
        return executionId;
    }

    @Override
    public Instant timestamp() {
        return timestamp;
    }

    @Override
    public Map<String, Object> eventMetaData() {
        return metaData;
    }

    @Override
    public String type() {
        return RuntimeEventType.TOOL_CALL_PREPARE.type();
    }
}
