package com.summit.core.tool;


import com.fasterxml.jackson.databind.JsonNode;
import com.summit.core.agent.ToolSpec;
import com.summit.core.json.LenientJsonReader;
import com.summit.core.workspace.WorkspaceAccessMode;
import lombok.Builder;
import lombok.NonNull;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;


/** Declaration of one tool exposed to the model. */
@Builder
public record ToolDefinition<T extends ToolExecutor>(
        @NonNull Integer maxOutput,
        @NonNull Long timeout,  //milliseconds
        @NonNull T executor,
        @NonNull Serializable id,
        @NonNull String name,
        String[] requiredArgs,
        String description,
        String parametersJsonSchema,
        ConcurrentPolicy concurrentPolicy
) {

    /** Only policies that explicitly declare concurrency may join a concurrent batch. */
    public boolean allowConcurrent(){
        return concurrentPolicy == ConcurrentPolicy.READ_ONLY
                || concurrentPolicy == ConcurrentPolicy.ISOLATED_MUTATION;
    }

    /**
     * Required parameters this call failed to supply. A key that is present but holds {@code null},
     * an empty string or whitespace counts as missing: JSON Schema's {@code required} only guarantees
     * the key exists, while a blank value is just as unusable to the executor.
     */
    public List<String> missingRequiredArgs(String args) {
        if (requiredArgs == null || requiredArgs.length == 0) {
            return List.of();
        }
        JsonNode root = LenientJsonReader.readFirstObject(args);
        if (root == null || !root.isObject()) {
            return List.of(requiredArgs);
        }
        List<String> missing = new ArrayList<>();
        for (String name : requiredArgs) {
            JsonNode value = root.get(name);
            if (value == null || value.isNull() || (value.isValueNode() && value.asText().isBlank())) {
                missing.add(name);
            }
        }
        return missing;
    }



    public boolean readOnly(){
        return concurrentPolicy != null &&  concurrentPolicy.equals(ConcurrentPolicy.READ_ONLY);
    }

    /**
     * Whether this tool belongs in the model-facing declarations of a request carrying this
     * whitelist — the only test that decides what the provider is told, so a run's tool list stays
     * identical round after round and its prefix cache survives.
     *
     * <p>{@code null} and empty both admit no application tool: an absent list must never widen to
     * "every registered tool". Framework kernel tools are admitted regardless — see
     * {@link KernelTools}, which explains why they are not the application's to grant or withhold.</p>
     */
    public boolean visibleToModel(List<String> whitelist) {
        return KernelTools.isKernel(name) || ToolSpec.named(whitelist, name);
    }

    /**
     * Whether this tool may actually run: visible under the whitelist and not named by the
     * per-round blacklist. Execution is the only thing the blacklist touches — it never changes
     * {@link #visibleToModel(List)}, which is what keeps the prompt prefix cacheable.
     */
    public boolean executableUnder(ToolSpec toolSpec) {
        List<String> whitelist = toolSpec == null ? null : toolSpec.getToolList();
        return !forbiddenBy(toolSpec) && visibleToModel(whitelist);
    }

    /** Whether the request's per-round blacklist names this tool. */
    public boolean forbiddenBy(ToolSpec toolSpec) {
        return toolSpec != null && toolSpec.forbids(name);
    }

    /**
     * Whether this tool may run under that workspace access tier. Only
     * {@link WorkspaceAccessMode#READ_ONLY} narrows anything, and it narrows writing tools only:
     * framework kernel tools run anywhere, and a tool that declares itself read-only has nothing to
     * withhold. Every other tier admits everything.
     *
     * <p>The single place this question is answered: the execution-time policy
     * ({@code WorkspaceAccessToolPolicy}) and the lookup ({@code search_tool}) both ask here, so a
     * tool the lookup shows is a tool the run will let it call. Two copies of this rule drifted
     * apart once already — the lookup hid tools the policy would have allowed.</p>
     */
    public boolean executableUnderWorkspace(WorkspaceAccessMode accessMode) {
        return accessMode != WorkspaceAccessMode.READ_ONLY || KernelTools.isKernel(name) || readOnly();
    }

}
