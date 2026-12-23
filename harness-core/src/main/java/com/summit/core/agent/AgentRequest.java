package com.summit.core.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.ReasoningEffortPreset;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.SkillConfig;
import com.summit.core.model.ModalityOptions;
import com.summit.core.workspace.WorkspaceOptions;
import com.summit.core.workspace.WorkspaceSpec;
import lombok.Builder;
import lombok.Data;
import lombok.NonNull;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;
import java.util.List;

@Data
@SuperBuilder
@Jacksonized
@JsonIgnoreProperties({"task", "imageGenerationOptions"})
public class AgentRequest {
    /** Rounds a run may take when its request states no budget of its own. */
    public static final int DEFAULT_MAX_STEPS = 500;

    /** Optional caller-provided identifier for this single execution. */
    private String executionId;

    /**
     * Model rounds this execution may take before the loop stops it; a non-positive value means
     * unstated and resolves to {@link #DEFAULT_MAX_STEPS}.
     *
     * <p>The budget belongs to the run, not to the process: a delegated short task states a small
     * number while a long autonomous run states its own, and a run that resumes keeps the number its
     * request declared. {@link Execution#create} copies it into the execution snapshot.</p>
     */
    @Builder.Default
    private int maxSteps = DEFAULT_MAX_STEPS;

    /**
     * Complete context snapshot for this execution. This is the only source of conversation
     * history; the runtime never loads messages by an identifier. Images are carried by a
     * {@code UserMessageEntity} in {@link ContextSpec#getContext()}.
     */
    @Builder.Default
    private @NonNull ContextSpec contextSpec = ContextSpec.builder().build();
    /** Tool admission specification (static whitelist and dynamic per-round blacklist). */
    @Builder.Default
    private ToolSpec toolSpec = ToolSpec.builder().build();
    /** Optional managed workspace specification. When absent, the runtime uses the local process working directory. */
    private final WorkspaceSpec workspaceSpec;

    /** Volatile per-request workspace controls (access tier, environment variables), separate from static {@link #workspaceSpec}. */
    private WorkspaceOptions workspaceOptions;

    /** Only the reference is persisted; the application resolves the exact MCP configuration revision. */
    private SensitiveDataSpec mcpConfigSpec;

    private SkillConfig skillConfig;

    @Builder.Default
    private AgentRuntimeParameters runtimeParameters = AgentRuntimeParameters.builder().build();

    /** Required model configuration revision when present; unresolved references never fall back to application defaults. */
    private SensitiveDataSpec modelConfigSpec;

    /**
     * Thinking strength of this execution, stated as a {@link ReasoningEffortPreset} or as a custom
     * strength the endpoint takes verbatim; absent leaves the effort its model configuration revision
     * states.
     *
     * <p>It rides on the request rather than on {@link #modelConfigSpec} so switching strength does not
     * churn frozen configuration revisions. The runtime gates the effective value before the
     * conversation starts and the adapter sends it untouched.</p>
     */
    private String reasoningEffort;

    /**
     * Per-call media specifications, inherited by every matching invocation of this execution.
     *
     * <p>{@code imageGenerationOptions} from earlier payloads is retired: it is listed as ignored on
     * this class, so an old request still restores and falls back to the configured defaults instead
     * of failing to parse.</p>
     */
    private ModalityOptions modalityOptions;

    /** Never {@code null}: a request that states no specifications carries the empty set. */
    public ModalityOptions getModalityOptions() {
        return modalityOptions == null ? ModalityOptions.EMPTY : modalityOptions;
    }

    /** Absent or disabled settings leave framework retries off. */
    private ModelRetryConfig retryConfig;

    /**
     * Per-execution dynamic HTTP headers for the primary model connection (e.g. session affinity
     * headers like {@code Command-Session-id}), kept out of {@link #modelConfigSpec} so dynamic
     * values do not churn frozen configuration revisions.
     */
    private java.util.Map<String, String> requestHeaders = java.util.Map.of();

    /**
     * Per-execution dynamic HTTP headers for a dedicated compaction connection when
     * {@code reuseModelForCompaction} is {@code false}.
     */
    private java.util.Map<String, String> compactRequestHeaders = java.util.Map.of();

    public void setRequestHeaders(java.util.Map<String, String> requestHeaders) {
        this.requestHeaders = com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
    }

    public void setCompactRequestHeaders(java.util.Map<String, String> compactRequestHeaders) {
        this.compactRequestHeaders = com.summit.core.conf.ModelHeaders.normalize(compactRequestHeaders);
    }

    public java.util.Map<String, String> requestHeadersOrEmpty() {
        return com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
    }

    public java.util.Map<String, String> compactRequestHeadersOrEmpty() {
        return com.summit.core.conf.ModelHeaders.normalize(compactRequestHeaders);
    }

    public abstract static class AgentRequestBuilder<C extends AgentRequest, B extends AgentRequestBuilder<C, B>> {
        private java.util.Map<String, String> requestHeaders = java.util.Map.of();
        private java.util.Map<String, String> compactRequestHeaders = java.util.Map.of();
        private String reasoningEffort;

        public B requestHeaders(java.util.Map<String, String> requestHeaders) {
            this.requestHeaders = com.summit.core.conf.ModelHeaders.normalize(requestHeaders);
            return self();
        }

        public B compactRequestHeaders(java.util.Map<String, String> compactRequestHeaders) {
            this.compactRequestHeaders = com.summit.core.conf.ModelHeaders.normalize(compactRequestHeaders);
            return self();
        }

        public B reasoningEffort(String reasoningEffort) {
            this.reasoningEffort = reasoningEffort;
            return self();
        }

        /** States the strength as a preset; {@code null} states none, exactly as leaving the field unset. */
        public B reasoningEffort(ReasoningEffortPreset preset) {
            return reasoningEffort(preset == null ? null : (String) preset.value());
        }
    }

    public AgentRuntimeParameters runtimeParametersOrDefault() {
        return runtimeParameters != null ? runtimeParameters : AgentRuntimeParameters.builder().build();
    }

    public ToolSpec toolSpecOrDefault() {
        return toolSpec != null ? toolSpec : ToolSpec.builder().build();
    }
}
