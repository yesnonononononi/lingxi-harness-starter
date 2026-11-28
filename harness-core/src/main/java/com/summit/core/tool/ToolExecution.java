package com.summit.core.tool;

import com.summit.core.conf.SkillConfig;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.workspace.Workspace;
import lombok.Builder;
import lombok.Data;

import java.util.Map;

@Builder
@Data
public class ToolExecution {
    private String id;
    private ToolDefinition<? extends ToolExecutor> toolDefinition;
    private String args;
    private final String executionId;
    private final int requestIndex;
    private final ExecutionControlSignal signal;
    /** Identity of the model invocation that requested this tool, retained across approval. */
    private String responseId;
    /** Id of the agent request (turn) this tool call belongs to. */
    private String turnId;
    private Workspace workspace;
    /** Host-side Skill resource root of this request; independent of the tool workspace. */
    private SkillConfig skillConfig;
    /** Opaque attributes carried from the originating {@code AgentRequest} down to the tool. */
    @Builder.Default
    private Map<String, Object> attributes = Map.of();

    /** Explicitly selected event metadata of the originating execution. */
    @Builder.Default
    private Map<String, Object> eventMetaData = Map.of();

    /**
     * What this call may do this round — admission spec, remote tools, workspace controls and the
     * out-of-workspace switch, as one decision. {@code null} means the caller carried none of it;
     * consumers read it through {@link #requireAccessScope()}.
     */
    private ToolAccessScope accessScope;

    public Map<String, Object> getEventMetaData() {
        return eventMetaData == null ? Map.of() : Map.copyOf(eventMetaData);
    }

    /**
     * This call's capabilities, never {@code null}: an absent scope reads as
     * {@link ToolAccessScope#UNRESTRICTED}, so "no per-round restriction" is stated once here
     * instead of as a null check in every consumer.
     */
    public ToolAccessScope requireAccessScope() {
        return accessScope == null ? ToolAccessScope.UNRESTRICTED : accessScope;
    }
}
