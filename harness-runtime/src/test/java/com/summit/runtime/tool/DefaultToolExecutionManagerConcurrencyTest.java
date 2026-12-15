package com.summit.runtime.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.mcp.McpSession;
import com.summit.core.mcp.McpToolGateway;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.runtime.RuntimeEnvironment;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.*;
import com.summit.runtime.tool.ToolExecutionBatchPlanner.ExecutionSegment;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Guards the batch scheduler's invariants: every requested call runs exactly once in original
 * order, contiguous concurrent calls run in parallel windows bounded by {@code concurrentToolLimit},
 * and serial barriers never overlap with adjacent segments.
 */
class DefaultToolExecutionManagerConcurrencyTest {

    // --- Pure planner tests ----------------------------------------------------------------

    @Test
    void plannerHandlesNullAndEmptyRequests() {
        assertEquals(List.of(), ToolExecutionBatchPlanner.plan(null, req -> true));
        assertEquals(List.of(), ToolExecutionBatchPlanner.plan(List.of(), req -> true));
        assertEquals(List.of(), ToolExecutionBatchPlanner.windows(null, 3));
        assertEquals(List.of(), ToolExecutionBatchPlanner.windows(List.of(), 3));
    }

    @Test
    void plannerPreservesOrderAndMarksOnlyMultiCallRunsConcurrent() {
        ToolCallRequest r0 = req("c0", "read", 0);
        ToolCallRequest r1 = req("c1", "read", 1);
        ToolCallRequest s2 = req("c2", "write", 2);
        ToolCallRequest r3 = req("c3", "read", 3);
        ToolCallRequest r4 = req("c4", "read", 4);

        List<ExecutionSegment> mixed = ToolExecutionBatchPlanner.plan(
                List.of(r0, r1, s2, r3, r4),
                req -> "read".equals(req.name()));

        assertEquals(List.of(
                new ExecutionSegment(true, List.of(r0, r1)),
                new ExecutionSegment(false, List.of(s2)),
                new ExecutionSegment(true, List.of(r3, r4))), mixed);

        // [R, W, R] -> each segment has size 1, so none are concurrent.
        List<ExecutionSegment> alternating = ToolExecutionBatchPlanner.plan(
                List.of(r0, s2, r3),
                req -> "read".equals(req.name()));

        assertEquals(List.of(
                new ExecutionSegment(false, List.of(r0)),
                new ExecutionSegment(false, List.of(s2)),
                new ExecutionSegment(false, List.of(r3))), alternating);

        // Single eligible call is also non-concurrent.
        assertEquals(List.of(new ExecutionSegment(false, List.of(r0))),
                ToolExecutionBatchPlanner.plan(List.of(r0), req -> true));
    }

    @Test
    void plannerWindowsClampLimitAndSliceContiguously() {
        List<ToolCallRequest> five = IntStream.range(0, 5)
                .mapToObj(i -> req("c" + i, "read", i))
                .toList();

        assertEquals(List.of(five.subList(0, 2), five.subList(2, 4), five.subList(4, 5)),
                ToolExecutionBatchPlanner.windows(five, 2));
        assertEquals(List.of(five), ToolExecutionBatchPlanner.windows(five, null));
        assertEquals(List.of(five), ToolExecutionBatchPlanner.windows(five, 10));
        assertEquals(List.of(five.subList(0, 1), five.subList(1, 2), five.subList(2, 3),
                        five.subList(3, 4), five.subList(4, 5)),
                ToolExecutionBatchPlanner.windows(five, 0));
        assertEquals(List.of(five.subList(0, 1), five.subList(1, 2), five.subList(2, 3),
                        five.subList(3, 4), five.subList(4, 5)),
                ToolExecutionBatchPlanner.windows(five, 1));

        List<ToolCallRequest> four = five.subList(0, 4);
        assertEquals(List.of(four.subList(0, 2), four.subList(2, 4)),
                ToolExecutionBatchPlanner.windows(four, 2));
    }

    // --- Existing batch scheduler invariants -----------------------------------------------

    @Test
    void concurrentBatchFittingInsideLimitRunsEachCallOnce() {
        Map<String, AtomicInteger> runs = new ConcurrentHashMap<>();
        ToolDefinition<?> tool = readOnlyTool("search_tool", runs);

        try (DefaultToolExecutionManager manager = manager(context(5, tool))) {
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("search_tool", "search_tool"), List.of("search_tool")));

            assertEquals(List.of("call-0", "call-1"), idsOf(results));
            assertEquals(1, runs.get("call-0").get());
            assertEquals(1, runs.get("call-1").get());
        }
    }

    @Test
    void concurrentBatchExceedingLimitRunsEachCallOnce() {
        Map<String, AtomicInteger> runs = new ConcurrentHashMap<>();
        ToolDefinition<?> tool = readOnlyTool("search_tool", runs);

        try (DefaultToolExecutionManager manager = manager(context(2, tool))) {
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("search_tool", "search_tool", "search_tool", "search_tool", "search_tool", "search_tool"),
                    List.of("search_tool")));

            assertEquals(6, results.size());
            assertEquals(List.of("call-0", "call-1", "call-2", "call-3", "call-4", "call-5"), idsOf(results));
            runs.forEach((callId, count) ->
                    assertEquals(1, count.get(), "call " + callId + " must run exactly once"));
        }
    }

    @Test
    void serialBatchRunsEachCallOnceWithoutConcurrencyLimit() {
        Map<String, AtomicInteger> runs = new ConcurrentHashMap<>();
        ToolDefinition<?> tool = serialTool("edit", runs);

        try (DefaultToolExecutionManager manager = manager(context(null, tool))) {
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("edit", "edit"), List.of("edit")));

            assertEquals(List.of("call-0", "call-1"), idsOf(results));
            assertEquals(1, runs.get("call-0").get());
            assertEquals(1, runs.get("call-1").get());
        }
    }

    // --- Segmented concurrency & windowed limits -------------------------------------------

    @Test
    void mixedBatchRunsContiguousConcurrentSegmentsInParallelSeparatedBySerialBarrierAndPreservesOrder() {
        CountDownLatch seg1BothStarted = new CountDownLatch(2);
        CountDownLatch seg2BothStarted = new CountDownLatch(2);
        AtomicInteger seg1Completed = new AtomicInteger();
        AtomicBoolean writeSawSeg1Finished = new AtomicBoolean(false);
        AtomicBoolean seg2SawWriteFinished = new AtomicBoolean(true);
        AtomicBoolean writeCompleted = new AtomicBoolean(false);

        ToolDefinition<?> read = ToolDefinition.builder()
                .id("read").name("read").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(exec -> {
                    int idx = exec.getRequestIndex();
                    if (idx < 2) {
                        seg1BothStarted.countDown();
                        assertTrue(await(seg1BothStarted), "first segment calls must run concurrently");
                        seg1Completed.incrementAndGet();
                    } else {
                        if (!writeCompleted.get()) {
                            seg2SawWriteFinished.set(false);
                        }
                        seg2BothStarted.countDown();
                        assertTrue(await(seg2BothStarted), "second segment calls must run concurrently");
                    }
                    return ToolExecuteResult.success("r:" + exec.getId());
                })
                .build();

        ToolDefinition<?> write = ToolDefinition.builder()
                .id("write").name("write").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL).hasSideEffects(true)
                .executor(exec -> {
                    writeSawSeg1Finished.set(seg1Completed.get() == 2);
                    writeCompleted.set(true);
                    return ToolExecuteResult.success("w:" + exec.getId());
                })
                .build();

        try (DefaultToolExecutionManager manager = manager(context(5, read, write))) {
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("read", "read", "write", "read", "read"),
                    List.of("read", "write")));

            assertTrue(writeSawSeg1Finished.get(), "serial barrier must wait for preceding concurrent segment");
            assertTrue(seg2SawWriteFinished.get(), "following concurrent segment must wait for serial barrier");
            assertEquals(List.of("call-0", "call-1", "call-2", "call-3", "call-4"), idsOf(results));
            assertEquals(List.of("r:call-0", "r:call-1", "w:call-2", "r:call-3", "r:call-4"),
                    results.stream().map(ToolExecuteResult::getToolOutput).toList());
        }
    }

    @Test
    void concurrentSegmentRunsInSequentialWindowsCappedAtLimit() {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        CountDownLatch firstWindowEntered = new CountDownLatch(2);
        CountDownLatch secondWindowEntered = new CountDownLatch(2);

        ToolDefinition<?> read = ToolDefinition.builder()
                .id("read").name("read").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(exec -> {
                    int current = inFlight.incrementAndGet();
                    maxInFlight.accumulateAndGet(current, Math::max);
                    try {
                        int idx = exec.getRequestIndex();
                        if (idx < 2) {
                            firstWindowEntered.countDown();
                            assertTrue(await(firstWindowEntered), "window 1 must run in parallel");
                        } else if (idx < 4) {
                            secondWindowEntered.countDown();
                            assertTrue(await(secondWindowEntered), "window 2 must run in parallel");
                        }
                        return ToolExecuteResult.success("ok-" + idx);
                    } finally {
                        inFlight.decrementAndGet();
                    }
                })
                .build();

        try (DefaultToolExecutionManager manager = manager(context(2, read))) {
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("read", "read", "read", "read", "read"),
                    List.of("read")));

            assertEquals(2, maxInFlight.get(), "concurrency must peak at limit=2 across windows [2, 2, 1]");
            assertEquals(List.of("call-0", "call-1", "call-2", "call-3", "call-4"), idsOf(results));
        }
    }

    @Test
    void eachConcurrentSegmentAppliesLimitIndependentlyAndTimeoutZeroActsAsBarrier() {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        CountDownLatch seg1Window = new CountDownLatch(2);
        CountDownLatch seg2Window = new CountDownLatch(2);

        ToolDefinition<?> timedRead = ToolDefinition.builder()
                .id("read").name("read").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(exec -> {
                    int current = inFlight.incrementAndGet();
                    maxInFlight.accumulateAndGet(current, Math::max);
                    try {
                        if (exec.getRequestIndex() < 2) {
                            seg1Window.countDown();
                            assertTrue(await(seg1Window), "first segment window 1 must run concurrently");
                        } else if (exec.getRequestIndex() >= 4 && exec.getRequestIndex() < 6) {
                            seg2Window.countDown();
                            assertTrue(await(seg2Window), "second segment window 1 must run concurrently");
                        }
                        return ToolExecuteResult.success("timed");
                    } finally {
                        inFlight.decrementAndGet();
                    }
                })
                .build();

        ToolDefinition<?> inlineNoTimeout = ToolDefinition.builder()
                .id("inline_read").name("inline_read").maxOutput(1000).timeout(0L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(exec -> {
                    assertEquals(0, inFlight.get(), "timeout<=0 must act as serial barrier");
                    return ToolExecuteResult.success("inline");
                })
                .build();

        try (DefaultToolExecutionManager manager = manager(context(2, timedRead, inlineNoTimeout))) {
            // [read, read, read, inline_read(barrier), read, read, read, missing(barrier)]
            List<ToolExecuteResult> results = manager.execute(command(
                    List.of("read", "read", "read", "inline_read", "read", "read", "read", "missing_tool"),
                    List.of("read", "inline_read")));

            assertEquals(2, maxInFlight.get());
            assertEquals(8, results.size());
            assertEquals(ToolCallStatus.REJECTED, results.get(7).getStatus());
            assertEquals(List.of("call-0", "call-1", "call-2", "call-3", "call-4", "call-5", "call-6", "call-7"),
                    idsOf(results));
        }
    }

    @Test
    void mcpGatewayCallsAreUnwrappedBeforeSegmentPlanning() {
        List<String> executionOrder = new CopyOnWriteArrayList<>();
        CountDownLatch remoteReadsParallel = new CountDownLatch(2);

        ToolDefinition<?> gateway = ToolDefinition.builder()
                .id(McpToolGateway.NAME).name(McpToolGateway.NAME)
                .maxOutput(1000).timeout(1_000L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL).hasSideEffects(true)
                .executor(exec -> ToolExecuteResult.err("unwrapped should bypass gateway"))
                .build();

        ToolDefinition<?> remoteConcurrentA = ToolDefinition.builder()
                .id("mcp_a").name("mcp_a").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(exec -> {
                    remoteReadsParallel.countDown();
                    assertTrue(await(remoteReadsParallel));
                    executionOrder.add(exec.getId());
                    return ToolExecuteResult.success("a");
                })
                .build();

        ToolDefinition<?> remoteSerial = ToolDefinition.builder()
                .id("mcp_mut").name("mcp_mut").maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL).hasSideEffects(true)
                .executor(exec -> {
                    executionOrder.add(exec.getId());
                    return ToolExecuteResult.success("mut");
                })
                .build();

        McpToolScope scope = McpToolScope.of(List.of(new McpSession() {
            @Override
            public String name() { return "s"; }

            @Override
            public List<ToolDefinition<? extends ToolExecutor>> tools() {
                return List.of(remoteConcurrentA, remoteSerial);
            }

            @Override
            public void close() {}
        }));

        try (DefaultToolExecutionManager manager = manager(context(4, gateway))) {
            ToolExecuteCommand cmd = ToolExecuteCommand.builder()
                    .requests(List.of(
                            new ToolCallRequest("c0", McpToolGateway.NAME, 0, "{\"name\":\"mcp_a\",\"arguments\":{}}"),
                            new ToolCallRequest("c1", McpToolGateway.NAME, 1, "{\"name\":\"mcp_a\",\"arguments\":{}}"),
                            new ToolCallRequest("c2", McpToolGateway.NAME, 2, "{\"name\":\"mcp_mut\",\"arguments\":{}}")))
                    .executionId("exec-mcp")
                    .workspace(workspace())
                    .mcpToolScope(scope)
                    .toolSpec(ToolSpec.builder().toolList(List.of()).build())
                    .responseId("1234567890123456789")
                    .build();

            List<ToolExecuteResult> results = manager.execute(cmd);

            assertEquals(List.of("c0", "c1", "c2"), idsOf(results));
            assertEquals(List.of("a", "a", "mut"), results.stream().map(ToolExecuteResult::getToolOutput).toList());
            assertEquals("c2", executionOrder.get(2), "serial remote mutation must run after concurrent remote reads");
        }
    }

    // --- Helpers ---------------------------------------------------------------------------

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static ToolCallRequest req(String id, String name, int index) {
        return new ToolCallRequest(id, name, index, "{}");
    }

    private ToolDefinition<?> readOnlyTool(String name, Map<String, AtomicInteger> runs) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(1000).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> {
                    runs.computeIfAbsent(execution.getId(), key -> new AtomicInteger()).incrementAndGet();
                    return ToolExecuteResult.success("ok");
                })
                .build();
    }

    private ToolDefinition<?> serialTool(String name, Map<String, AtomicInteger> runs) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(1000).timeout(0L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(execution -> {
                    runs.computeIfAbsent(execution.getId(), key -> new AtomicInteger()).incrementAndGet();
                    return ToolExecuteResult.success("ok");
                })
                .build();
    }

    private ToolExecutionContext context(Integer concurrentToolLimit, ToolDefinition<?>... tools) {
        return ToolExecutionContext.builder()
                .toolRegistry(new ToolRegistry(List.of(tools)))
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of()))
                .concurrentToolLimit(concurrentToolLimit)
                .build();
    }

    private DefaultToolExecutionManager manager(ToolExecutionContext context) {
        return new DefaultToolExecutionManager(
                context,
                invocation -> invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext()),
                List.of());
    }

    private ToolExecuteCommand command(List<String> toolNames, List<String> allowedTools) {
        List<ToolCallRequest> requests = IntStream.range(0, toolNames.size())
                .mapToObj(index -> new ToolCallRequest("call-" + index, toolNames.get(index), index, "{}"))
                .toList();
        return ToolExecuteCommand.builder()
                .requests(requests)
                .executionId("execution-1")
                .workspace(workspace())
                .toolSpec(ToolSpec.builder().toolList(allowedTools).build())
                .responseId("1234567890123456789")
                .build();
    }

    private List<String> idsOf(List<ToolExecuteResult> results) {
        List<String> ids = new ArrayList<>();
        for (ToolExecuteResult result : results) {
            ids.add(result.getId());
        }
        return ids;
    }

    private Workspace workspace() {
        return new Workspace() {
            @Override
            public String id() {
                return "workspace-1";
            }

            @Override
            public RuntimeEnvironment runtimeEnvironment() {
                return null;
            }

            @Override
            public String workDir() {
                return ".";
            }

            @Override
            public Path resolve(String path) {
                return Path.of(path);
            }
        };
    }
}
