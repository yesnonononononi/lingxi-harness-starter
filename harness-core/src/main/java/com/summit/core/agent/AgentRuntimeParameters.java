package com.summit.core.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.summit.core.conversation.event.AgentEvent;
import lombok.Builder;
import lombok.Data;
import lombok.extern.jackson.Jacksonized;

import java.util.Map;

/**
 * Per-run controls for an agent request.
 *
 * <p>Workspace confinement is not decided here: the authoritative switch is
 * {@code AgentRequest.workspaceOptions.accessMode}, enforced by
 * {@code ToolDefinition#executableUnderWorkspace}. An earlier boolean did nothing but travel five
 * layers deep without any policy reading it.</p>
 */
@Data
@Builder
@Jacksonized
@JsonIgnoreProperties({"allowOutsideWorkspace"})
public class AgentRuntimeParameters {

    /** Opaque per-run attributes for application policies. The runtime only carries them and never inspects a key. */
    @Builder.Default
    private Map<String, Object> attributes = Map.of();

    /**
     *  the field can be transported with the {@link AgentEvent}
     */
    @Builder.Default
    private Map<String, Object> eventMetaData = Map.of();

    /**
     * Both maps are snapshotted here, at construction, so a caller mutating its own map afterwards
     * cannot reach a request that was already handed off. {@link Builder} targets this constructor,
     * which is why the snapshot has to happen here rather than only in the getter.
     */
    public AgentRuntimeParameters(Map<String, Object> attributes, Map<String, Object> eventMetaData) {
        this.attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        this.eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }

    public Map<String, Object> getEventMetaData() {
        return eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }

    public void setEventMetaData(Map<String, Object> eventMetaData) {
        this.eventMetaData = eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }

}
