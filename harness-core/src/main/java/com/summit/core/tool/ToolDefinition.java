package com.summit.core.tool;


import com.summit.core.agent.ToolSpec;
import com.summit.core.json.LenientJsonReader;
import com.summit.core.workspace.WorkspaceAccessMode;
import lombok.Builder;
import lombok.NonNull;

import java.io.Serializable;
import java.util.List;


/** Declaration of one tool exposed to the model. */
@Builder
public record ToolDefinition<T extends ToolExecutor>(
        @NonNull Integer maxOutput,
        @NonNull Long timeout,  //milliseconds
        @NonNull T executor,
        @NonNull Serializable id,
        @NonNull String name,
        ToolArgumentsContract argumentsContract,
        String description,
        String parametersJsonSchema,
        ConcurrentPolicy concurrentPolicy,
        Boolean hasSideEffects,
        OutputTruncation outputTruncation,
        /**
         * How this call may sit in its tool batch: {@link ToolExecutionMode#EXCLUSIVE} refuses the
         * call whenever the batch names anything else (see {@code DefaultToolExecutionManager}).
         */
        ToolExecutionMode executionMode
) {

    public ToolDefinition {
        // Derived here rather than at every construction site: the contract is exactly what the
        // schema shows the model, so one entry point keeps structured parameters, raw schema strings
        // and remote MCP schemas from drifting into three different enforcement levels. Callers
        // normally leave the component null and let it be read back from the schema.
        argumentsContract = argumentsContract == null
                ? ToolArgumentsContract.from(LenientJsonReader.readTree(parametersJsonSchema))
                : argumentsContract;
        concurrentPolicy = concurrentPolicy == null ? ConcurrentPolicy.SERIAL : concurrentPolicy;
        hasSideEffects = hasSideEffects == null ? Boolean.TRUE : hasSideEffects;
        outputTruncation = outputTruncation == null ? OutputTruncation.HEAD : outputTruncation;
        executionMode = executionMode == null ? ToolExecutionMode.STANDARD : executionMode;
    }

    /** Only policies that explicitly declare concurrency may join a concurrent segment. */
    public boolean allowConcurrent(){
        return concurrentPolicy == ConcurrentPolicy.CONCURRENT;
    }

    /**
     * What a call broke against the schema's declared argument contract, phrased for the model;
     * empty when the call complies.
     *
     * <p>The single place this question is answered — the execution layer asks here and nowhere
     * else, so it enforces exactly what the model was shown. Arguments are read leniently because
     * they are model output: a fenced or prose-wrapped object still counts as the object it is.</p>
     */
    public List<String> argumentViolations(String args) {
        return argumentsContract.violationsIn(args);
    }


    public boolean readOnly(){
        return !hasSideEffects;
    }

    /**
     * Whether this tool belongs in the model-facing declarations of a request carrying this
     * whitelist — the only test that decides what the provider is told, so a run's tool list stays
     * identical round after round and its prefix cache survives.
     *
     * <p>{@code null} and empty both admit no application tool: an absent list must never widen to
     * "every registered tool". Framework kernel tools are admitted regardless — see
     * {@link KernelTools}, which explains why they are not the application's to grant or withhold.
     *
     * <p>A deferred tool is deliberately absent here: being declared is exactly what it is not, and
     * the lookup plus the gateway are how the model reaches it.</p>
     */
    public boolean visibleToModel(List<String> whitelist) {
        return KernelTools.isKernel(name) || ToolSpec.named(whitelist, name);
    }

    /**
     * Whether this tool is disclosed on demand: executable under the request's {@code toolSpec} only
     * because its on-demand list names it (see {@code ToolSpec.deferredTools}).
     *
     * <p>A forbidden name is never deferred — the per-round blacklist wins over the disclosure list.
     */
    public boolean deferredUnder(ToolSpec toolSpec) {
        return toolSpec != null && !forbiddenBy(toolSpec) && toolSpec.deferred(name);
    }

    /**
     * Whether this tool may actually run: declared (or kernel) under the whitelist, or disclosed on
     * demand, and never named by the per-round blacklist.
     *
     * <p>Execution is the only thing the blacklist touches — it never changes
     * {@link #visibleToModel(List)}, which is what keeps the prompt prefix cacheable. The deferral
     * list moves the other half only: it grants execution without adding a declaration.</p>
     */
    public boolean executableUnder(ToolSpec toolSpec) {
        List<String> whitelist = toolSpec == null ? null : toolSpec.getToolList();
        return !forbiddenBy(toolSpec) && (visibleToModel(whitelist) || deferredUnder(toolSpec));
    }

    /** Whether the request's per-round blacklist names this tool. */
    public boolean forbiddenBy(ToolSpec toolSpec) {
        return toolSpec != null && toolSpec.forbids(name);
    }

    /**
     * Whether this tool may run under that workspace access tier. Only
     * {@link WorkspaceAccessMode#READ_ONLY} narrows anything, and it narrows tools with side effects
     * only: framework kernel tools run anywhere, and a tool that declares {@code hasSideEffects == false}
     * has nothing to withhold. Every other tier admits everything.
     *
     * <p>The single place this question is answered: the execution-time interceptor
     * ({@code WorkspaceAccessInterceptor}) and the lookup ({@code search_tool}) both ask here, so a
     * tool the lookup shows is a tool the run will let it call. Two copies of this rule drifted
     * apart once already — the lookup hid tools the interceptor would have allowed.</p>
     */
    public boolean executableUnderWorkspace(WorkspaceAccessMode accessMode) {
        return accessMode != WorkspaceAccessMode.READ_ONLY || KernelTools.isKernel(name) || !hasSideEffects;
    }

}
