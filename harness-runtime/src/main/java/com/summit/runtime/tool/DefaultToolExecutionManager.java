package com.summit.runtime.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.ToolCallEndEvent;
import com.summit.core.conversation.event.ToolCallStartEvent;
import com.summit.core.interceptor.InterceptorProcessor;
import com.summit.core.interceptor.InvocationContext;
import com.summit.core.mcp.McpToolGateway;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.*;
import lombok.Getter;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.*;

@Slf4j
@Getter
public class DefaultToolExecutionManager implements ToolExecutionManager, AutoCloseable {

    private final ToolExecutionContext toolExecutionContext;
    private final InterceptorProcessor<ToolExecution> interceptorProcessor;
    private final List<ToolExecutionPolicy> executionPolicies;
    /**
     * Keep blocking tools away from the JVM-wide common pool. Virtual threads make command and
     * network I/O cheap without imposing a permanent platform-thread pool.
     */
    private final ExecutorService toolExecutor = Executors.newVirtualThreadPerTaskExecutor();

    /** Slice of the tool wait that bounds how late a stop request can be honoured. */
    private static final long CANCEL_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(200);


    public DefaultToolExecutionManager(ToolExecutionContext toolExecutionContext,
                                       InterceptorProcessor<ToolExecution> interceptorProcessor,
                                       List<ToolExecutionPolicy> executionPolicies) {
        this.toolExecutionContext = toolExecutionContext;
        this.interceptorProcessor = interceptorProcessor;
        this.executionPolicies = executionPolicies == null ? List.of() : executionPolicies.stream()
                .sorted(java.util.Comparator.comparingInt(ToolExecutionPolicy::order)).toList();
    }

    @Override
    public ToolRegistry toolRegistry() {
        return this.toolExecutionContext.toolRegistry();
    }


    @Override
    public void close() {
        toolExecutor.shutdownNow();
    }

    /**
     * Runs every requested call exactly once in the original request order.
     *
     * <p>Contiguous concurrently-eligible calls ({@code allowConcurrent() && timeout > 0}) are
     * grouped into parallel segments separated by serial barriers, without ever reordering calls.
     * Each multi-call concurrent segment is executed in sequential windows capped at
     * {@code concurrentToolLimit}: calls within a window run concurrently and join before the next
     * window starts. Single-call segments, single-call remainder windows, and any window reached after
     * cancellation is requested run inline via {@link #process}.</p>
     *
     * <p>The limit is consulted only on concurrent segments: {@code concurrentToolLimit} is an
     * optional setting, and a serial batch must not be failed by unboxing a value it never
     * consults.</p>
     */
    @Override
    public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
        // Normalized before anything reads a call: concurrency, resolution, admission, truncation and
        // events must all see the remote tool a gateway call names, never the gateway itself.
        ToolExecuteCommand toolExecuteCommand = unwrapGatewayCalls(command);
        List<ToolCallRequest> requests = toolExecuteCommand.requests();
        List<ToolExecutionBatchPlanner.ExecutionSegment> segments = ToolExecutionBatchPlanner.plan(
                requests, request -> isConcurrentEligible(toolExecuteCommand, request));
        List<ToolExecuteResult> result = new ArrayList<>(requests == null ? 0 : requests.size());

        for (ToolExecutionBatchPlanner.ExecutionSegment segment : segments) {
            if (!segment.concurrent()) {
                for (ToolCallRequest request : segment.requests()) {
                    result.add(process(toolExecuteCommand, request));
                }
                continue;
            }

            for (List<ToolCallRequest> window : ToolExecutionBatchPlanner.windows(
                    segment.requests(), toolExecutionContext.concurrentToolLimit())) {
                if (window.size() == 1 || isCancelRequired(toolExecuteCommand.signal())) {
                    for (ToolCallRequest request : window) {
                        result.add(process(toolExecuteCommand, request));
                    }
                } else {
                    result.addAll(concurrentExecute(window, toolExecuteCommand));
                }
            }
        }

        return result;
    }


    private List<ToolExecuteResult> concurrentExecute(List<ToolCallRequest> requests, ToolExecuteCommand toolExecuteCommand) {
        List<CompletableFuture<ToolExecuteResult>> tasks = new ArrayList<>();
        for (ToolCallRequest request : requests) {
            CompletableFuture<ToolExecuteResult> f = CompletableFuture.supplyAsync(
                    () -> process(toolExecuteCommand, request), toolExecutor);

            tasks.add(f);
        }

        CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();


        return tasks.stream().map(CompletableFuture::join).toList();
    }


    /**
     * Concurrent execution requires an existing tool declaring {@link ConcurrentPolicy#CONCURRENT}
     * with a positive timeout; {@code timeout <= 0} runs inline without a future to cancel.
     */
    private boolean isConcurrentEligible(ToolExecuteCommand command, ToolCallRequest request) {
        ToolDefinition<?> tool = command.resolve(toolExecutionContext.toolRegistry(), request.name());
        return tool != null && tool.allowConcurrent() && tool.timeout() > 0;
    }

    private static boolean isCancelRequired(ExecutionControlSignal signal) {
        return signal != null && signal.isCancelRequired();
    }


    public ToolExecuteResult process(ToolExecuteCommand toolExecuteCommand, ToolCallRequest request) {

        ToolDefinition<?> toolDef = toolExecuteCommand.resolve(
                this.toolExecutionContext.toolRegistry(), request.name());

        // A stop request must not start new work: the remaining calls of a serial batch, and tools
        // without a timeout, which run inline and have no future to cancel — for those this check
        // is their only cancellation point. The result still needs an end event and a call
        // identity: skipping them leaves the card stuck in "calling" and the conversation unable
        // to answer the tool call it already announced.
        ExecutionControlSignal signal = toolExecuteCommand.signal();
        if (signal != null && signal.isCancelRequired()) {
            return publishEndEvent(toolExecuteCommand, request, toolDef,
                    identified(ToolExecuteResult.err("tool execution cancelled"),
                            request.id(), toolDef, request.requestIndex(), ToolCallStatus.CANCELLED));
        }
        try {
            if (toolDef == null) {
                return publishEndEvent(toolExecuteCommand, request, null,
                        identified(ToolExecuteResult.rejected("Tool not found"),
                                request.id(),
                                null,
                                request.requestIndex(),
                                ToolCallStatus.REJECTED
                        ));
            }

            if (!admissible(toolDef, toolExecuteCommand)) {
                return publishEndEvent(toolExecuteCommand, request, toolDef, identified(ToolExecuteResult.rejected(
                                "Tool '" + toolDef.name() + "' is not allowed for this agent request: "
                                        + "it is not part of the tool set this run is confined to"),
                        request.id(), toolDef, request.requestIndex(), ToolCallStatus.REJECTED));
            }

            // A call declared EXCLUSIVE tolerates no company in its batch: a call that acts on the round
            // itself, sharing a round with work requested in the same breath, would settle that round
            // around an unrelated request. The refusal is per call, not per batch — the remaining calls
            // still run and their results stay usable, while the model is told to issue this one alone.
            if (toolDef.executionMode() == ToolExecutionMode.EXCLUSIVE && batchSize(toolExecuteCommand) > 1) {
                return publishEndEvent(toolExecuteCommand, request, toolDef,
                        identified(ToolExecuteResult.rejected(
                                        "Tool '" + toolDef.name() + "' must be the only call in its tool batch: this "
                                                + "batch carries " + batchSize(toolExecuteCommand)
                                                + " calls. Call it alone in a round with no other tool call."),
                                request.id(), toolDef, request.requestIndex(), ToolCallStatus.REJECTED));
            }

            ToolExecution toolExecution = createToolExecution(request, toolDef, toolExecuteCommand);

            ToolExecuteResult result = applyPolicies(toolExecution);

            if (result != null) { // tool has not been conducted
                result = identified(result, request.id(), toolDef, request.requestIndex(), ToolCallStatus.REJECTED);
                return publishEndEvent(toolExecuteCommand, request, toolDef, result);
            }

            ToolExecuteResult executed = this.executeTool(toolDef, toolExecution, toolExecuteCommand, request);

            result = identified(executed, request.id(), toolDef, request.requestIndex(), ToolCallStatus.FAILED);

            return publishEndEvent(toolExecuteCommand, request, toolDef, result);

        } catch (Throwable e) {

            ToolExecuteResult err = identified(ToolExecuteResult.err("Tool execution error" + e.getMessage()),
                    request.id(), toolDef, request.requestIndex(), ToolCallStatus.FAILED);

            return publishEndEvent(toolExecuteCommand, request, toolDef, err);
        }
    }

    /**
     * Rewrites each gateway call into the call of the remote tool it names (see {@link McpToolGateway}).
     * The gate is the same one every static tool goes through: the registry holds the gateway and the
     * run admits it — which it always does, the gateway being a framework kernel tool. Without a
     * registered gateway, the call is not a call this run could have made, so it stays as it is and
     * admission refuses it.
     */
    private ToolExecuteCommand unwrapGatewayCalls(ToolExecuteCommand command) {
        List<ToolCallRequest> requests = command.requests();
        if (requests == null || requests.stream().noneMatch(request -> McpToolGateway.isGateway(request.name()))) {
            return command;
        }
        ToolRegistry registry = toolExecutionContext.toolRegistry();
        ToolDefinition<?> gateway = registry.getTool(McpToolGateway.NAME);
        if (gateway == null || !toolExecutionContext.allowToolExecution(gateway, command.requireToolSpec())) {
            return command;
        }
        ToolSpec spec = command.requireToolSpec();
        return command.withRequests(requests.stream()
                .map(request -> McpToolGateway.unwrap(request, command.mcpToolScope(), registry, spec))
                .toList());
    }

    /**
     * Whether a call is admitted under the run's whitelist: either the tool is a framework kernel
     * tool, the whitelist names it, or the tool belongs to this request's own
     * {@link com.summit.core.mcp.McpToolScope} — a discovered name cannot be written into a list
     * authored before the servers were contacted, so scope membership stands in for that entry. A
     * {@code null} or empty whitelist admits no other static tool. The per-round blacklist is checked
     * first and applies to remote tools too: it is the caller's only way to switch a tool off without
     * changing the declarations the prefix cache is built from.
     */
    private boolean admissible(ToolDefinition<?> tool, ToolExecuteCommand command) {
        ToolSpec spec = command.requireToolSpec();
        if (tool.forbiddenBy(spec)) {
            return false;
        }
        return this.toolExecutionContext.allowToolExecution(tool, spec)
                || command.mcpToolScope().getTool(tool.name()) != null;
    }


    /** How many calls this batch carries; a missing request list counts as none. */
    private static int batchSize(ToolExecuteCommand command) {
        List<ToolCallRequest> requests = command.requests();
        return requests == null ? 0 : requests.size();
    }

    private Map<String, Object> mergeMetaData(Map<String, Object> metaData, Map<String, Object> toolMetaData) {
        Map<String, Object> newMapData = new HashMap<>(Map.copyOf(metaData));

        Objects.requireNonNullElse(toolMetaData, Map.<String, Object>of())
                .forEach(newMapData::putIfAbsent);

        return newMapData;
    }


    private ToolExecuteResult publishEndEvent(ToolExecuteCommand command,
                                              ToolCallRequest request,
                                              ToolDefinition<?> tool,
                                              ToolExecuteResult result
    ) {
        String toolName = tool == null ? request.name() : tool.name();
        // Every exit of process() publishes through here, so this is the single place a result gets
        // the name its failures are grouped by: normally the resolved target tool, and for a call
        // naming a tool that does not exist, the name the model wrote — inventing names must not all
        // land in one bucket.
        result.setToolName(toolName);
        toolExecutionContext.runtimeEventPublisher().onToolCallOutput(new ToolCallEndEvent(
                        request.id(),
                        command.executionId(),
                        command.responseId(),
                        toolName,
                        request.arguments(),
                        result.getToolOutput(),
                        mergeMetaData(command.eventMetaData(), result.getToolMetaData()),
                        result.getStatus(),
                        request.requestIndex()
                )
        );
        return result;
    }


    /**
     * Builds the per-call execution from its request. Workspace tools require a workspace;
     * host-side resource readers explicitly opt out through their executor contract.
     */
    private ToolExecution createToolExecution(@NonNull ToolCallRequest request, ToolDefinition<?> tool, ToolExecuteCommand command) {
        Workspace workspace = command.workspace();
        if (workspace == null && tool.executor().requiresWorkspace()) {
            throw new IllegalStateException(
                    "No workspace provided for tool '" + request.name() + "': AgentRequest.workspaceSpec is required");
        }
        return ToolExecution.builder()
                .id(request.id())
                .toolDefinition(tool)
                .executionId(command.executionId())
                .responseId(command.responseId())
                .turnId(command.executionId())
                .workspace(workspace)
                .skillConfig(command.skillConfig())
                .args(request.arguments())
                .requestIndex(request.requestIndex())
                .signal(command.signal())
                .attributes(command.attributes())
                .eventMetaData(command.eventMetaData())
                .accessScope(new ToolAccessScope(command.requireToolSpec(), command.mcpToolScope(),
                        command.workspaceOptions()))
                .build();
    }


    private ToolExecuteResult executeTool(ToolDefinition<?> toolDefinition,
                                          ToolExecution toolExecution,
                                          ToolExecuteCommand command,
                                          ToolCallRequest request
    ) throws Throwable {
        InvocationContext<ToolExecution> execute = InvocationContext.<ToolExecution>builder()
                .method(ToolExecutor.class.getMethod(
                        "execute", ToolExecution.class))
                .target(toolDefinition.executor())
                .context(toolExecution)
                .build();

        long timeoutMillis = toolDefinition.timeout();
        if (timeoutMillis <= 0) {
            return invokeTool(toolDefinition, toolExecution, command, execute, request);
        }
        Future<ToolExecuteResult> future = toolExecutor.submit(() -> {
            try {
                return invokeTool(toolDefinition, toolExecution, command, execute, request);
            } catch (Throwable e) {
                throw new CompletionException(e);
            }
        });

        try {
            return waitForOutcome(future, timeoutMillis, command.signal());
        }  catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return statusError("tool execution interrupted", ToolCallStatus.CANCELLED);

        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof CompletionException completion && completion.getCause() != null) {
                cause = completion.getCause();
            }
            throw cause;
        }

    }

    private ToolExecuteResult invokeTool(ToolDefinition<?> toolDefinition,
                                         ToolExecution toolExecution,
                                         ToolExecuteCommand command,
                                         InvocationContext<ToolExecution> invocation,
                                         ToolCallRequest request
    ) throws Throwable {

        toolExecutionContext.runtimeEventPublisher().onToolCall(new ToolCallStartEvent(
                toolExecution.getId(),
                toolExecution.getTurnId(),
                toolDefinition.name(),
                toolExecution.getArgs(),
                command.responseId(),
                command.eventMetaData(),
                request.requestIndex()
        ));

        return (ToolExecuteResult) interceptorProcessor.proceed(invocation);
    }

    /**
     * Waits for the tool in short slices so a cooperative stop request is noticed while it runs.
     *
     * <p>A single {@code get(timeout)} cannot observe the control signal: the flag is flipped by
     * another thread and does not complete the future. Re-checking between slices and cancelling
     * the future is the only way to take the wait back — cancelling interrupts the worker, which is
     * what lets a blocking command release its process (see
     * {@link com.summit.core.runtime.ProcessCoordinator#waitFor}).
     * Suspension is deliberately not treated this way: it stays a boundary decision, because
     * killing a command for a pause would destroy work that cannot be resumed.</p>
     */
    private ToolExecuteResult waitForOutcome(Future<ToolExecuteResult> future,
                                             long timeoutMillis,
                                             ExecutionControlSignal signal
    ) throws ExecutionException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                future.cancel(true);
                log.warn("tool execution timed out after {}ms", timeoutMillis);
                return statusError("tool execution timeout after " + timeoutMillis + "ms", ToolCallStatus.TIMED_OUT);
            }
            try {
                return future.get(Math.min(remaining, CANCEL_POLL_NANOS), TimeUnit.NANOSECONDS);
            } catch (TimeoutException slice) {
                if (signal != null && signal.isCancelRequired()) {
                    future.cancel(true);
                    return statusError("tool execution cancelled", ToolCallStatus.CANCELLED);
                }
            }
        }
    }

    private static ToolExecuteResult statusError(String message, ToolCallStatus status) {
        return ToolExecuteResult.builder()
                .code(0)
                .toolResultType(ToolResultType.NORMAL)
                .status(status)
                .toolOutput(message)
                .build();
    }

    /**
     * Stamps the call identity and resolved status onto a result: executors report their output only,
     * while the conversation and interceptors need the call id, definition and final status together.
     */
    private static @NonNull ToolExecuteResult identified(ToolExecuteResult result,
                                                         String id,
                                                         ToolDefinition<?> toolDefinition,
                                                         int requestIndex,
                                                         ToolCallStatus defaultFailureStatus) {
        ToolExecuteResult identified = result != null
                ? result
                : ToolExecuteResult.err("tool executor returned no result");
        identified.setId(id);
        identified.setToolSpecification(toolDefinition);
        identified.setRequestIndex(requestIndex);
        identified.setStatus(identified.resolveStatus(defaultFailureStatus));
        return identified;
    }

    private ToolExecuteResult applyPolicies(ToolExecution execution) {
        for (ToolExecutionPolicy policy : executionPolicies) {
            ToolExecuteResult result = policy.beforeExecution(execution);
            if (result != null) return result;
        }
        return null;
    }

}
