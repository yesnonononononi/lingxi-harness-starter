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
        List<ToolArgumentContract> argumentContracts,
        String description,
        String parametersJsonSchema,
        ConcurrentPolicy concurrentPolicy
) {

    public ToolDefinition {
        // Derived here rather than at every construction site: the contracts are exactly what the
        // schema shows the model, so one entry point keeps structured parameters, raw schema strings
        // and remote MCP schemas from drifting into three different enforcement levels. Callers
        // normally leave the component null and let it be read back from the schema.
        argumentContracts = argumentContracts == null || argumentContracts.isEmpty()
                ? ToolArgumentContract.listFrom(LenientJsonReader.readTree(parametersJsonSchema))
                : List.copyOf(argumentContracts);
    }

    /** Only policies that explicitly declare concurrency may join a concurrent batch. */
    public boolean allowConcurrent(){
        return concurrentPolicy == ConcurrentPolicy.READ_ONLY
                || concurrentPolicy == ConcurrentPolicy.ISOLATED_MUTATION;
    }

    /**
     * What a call broke against the schema's declared argument contracts, phrased for the model;
     * empty when the tool declares none or the call complies.
     *
     * <p>The single place this question is answered — the execution layer asks here and nowhere
     * else, so it enforces exactly what the model was shown. Arguments are read leniently because
     * they are model output: a fenced or prose-wrapped object still counts as the object it is.</p>
     */
    public List<String> argumentViolations(String args) {
        if (argumentContracts.isEmpty()) {
            return List.of();
        }
        JsonNode arguments = LenientJsonReader.readFirstObject(args);
        if (arguments == null || !arguments.isObject()) {
            // A tool that requires nothing can still be called with text its executor parses itself,
            // so the object shape is only demanded where a required argument depends on it.
            return argumentContracts.stream().anyMatch(ToolArgumentContract::required)
                    ? List.of("arguments must be a JSON object")
                    : List.of();
        }
        List<String> violations = new ArrayList<>();
        for (ToolArgumentContract contract : argumentContracts) {
            violations.addAll(contract.violationsIn(arguments));
        }
        return violations;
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
