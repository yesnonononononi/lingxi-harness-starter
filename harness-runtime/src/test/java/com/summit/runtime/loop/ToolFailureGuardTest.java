package com.summit.runtime.loop;

import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopResult;
import com.summit.core.tool.ToolCallStatus;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.runtime.agent.AgentConfig.ToolFailurePolicy;
import com.summit.runtime.agent.AgentConfig.ToolFailureTuning;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The counting rules that decide when a repeated tool call stops the run.
 *
 * <p>Thresholds under test: ERROR warns at 2 and stops at 4, REJECTED warns at 2 and stops at 3.</p>
 */
class ToolFailureGuardTest {

    private static final String WARNING_MARK = "[runtime-warning]";

    private static final ToolFailurePolicy POLICY = new ToolFailurePolicy(
            new ToolFailureTuning(2, 4), new ToolFailureTuning(2, 3));

    private final LoopContext context = LoopContext.builder().build();
    private final ToolFailureGuard guard = new ToolFailureGuard(POLICY);

    @Test
    void refusedCallsShareOneRunBudgetAcrossDifferentTools() {
        assertContinue(guard.afterTools(List.of(rejected("write_wiki")), context));
        assertContinue(guard.afterTools(List.of(rejected("execute_command")), context));
        LoopResult result = guard.afterTools(List.of(rejected("read_file")), context);

        assertEquals(LoopResult.Status.CANCELLED, result.status(),
                "switching targets must not escape the refusal budget");
        assertEquals(3, context.rejectedToolCalls());
    }

    @Test
    void ordinaryFailuresCountPerToolAndIgnoreOtherToolSuccess() {
        assertContinue(guard.afterTools(List.of(failed("execute_command")), context));
        // Another tool succeeding says nothing about this one.
        assertContinue(guard.afterTools(List.of(ok("read_file")), context));
        assertEquals(1, context.toolFailureStreak("execute_command"));

        assertContinue(guard.afterTools(List.of(failed("execute_command")), context));
        assertContinue(guard.afterTools(List.of(failed("execute_command")), context));
        LoopResult result = guard.afterTools(List.of(failed("execute_command")), context);

        assertEquals(LoopResult.Status.CANCELLED, result.status());
        assertTrue(result.message().contains("execute_command"));
    }

    @Test
    void successOfTheSameToolResetsItsStreak() {
        guard.afterTools(List.of(failed("execute_command")), context);
        guard.afterTools(List.of(ok("execute_command")), context);

        assertEquals(0, context.toolFailureStreak("execute_command"));
    }

    @Test
    void cancelledCallsNeitherCountNorReset() {
        guard.afterTools(List.of(failed("execute_command")), context);
        guard.afterTools(List.of(cancelled("execute_command")), context);
        guard.afterTools(List.of(cancelled("execute_command")), context);

        assertEquals(1, context.toolFailureStreak("execute_command"));
        assertEquals(0, context.rejectedToolCalls());
    }

    @Test
    void oneRoundCountsEveryCallAndWarnsOnce() {
        List<ToolExecuteResult> batch = List.of(failed("execute_command"), failed("execute_command"));
        assertContinue(guard.afterTools(batch, context));

        assertEquals(2, context.toolFailureStreak("execute_command"));
        assertEquals(1, batch.stream().filter(result -> result.getToolOutput().contains(WARNING_MARK)).count(),
                "one warning per band per round, however many calls failed");

        // Already past the threshold: no second identical sentence on the next round.
        List<ToolExecuteResult> next = List.of(failed("execute_command"));
        assertContinue(guard.afterTools(next, context));
        assertFalse(next.getFirst().getToolOutput().contains(WARNING_MARK));
    }

    @Test
    void failedCallsOfDifferentToolsKeepSeparateBuckets() {
        guard.afterTools(List.of(failed("first_tool"), failed("second_tool")), context);

        assertEquals(1, context.toolFailureStreak("first_tool"));
        assertEquals(1, context.toolFailureStreak("second_tool"));
    }

    @Test
    void terminatingRoundStillGetsItsExplanation() {
        List<ToolExecuteResult> batch = List.of(rejected("write_wiki"), rejected("write_wiki"), rejected("write_wiki"));
        LoopResult result = guard.afterTools(batch, context);

        assertEquals(LoopResult.Status.CANCELLED, result.status());
        assertTrue(result.message().contains("refused"));
        assertTrue(batch.getLast().getToolOutput().contains("terminated"),
                "the call that ended the run explains why in its own output");
    }

    private static void assertContinue(LoopResult result) {
        assertEquals(LoopResult.Status.CONTINUE, result.status());
    }

    private static ToolExecuteResult failed(String toolName) {
        return named(ToolExecuteResult.err("boom"), toolName);
    }

    private static ToolExecuteResult ok(String toolName) {
        return named(ToolExecuteResult.success("done"), toolName);
    }

    private static ToolExecuteResult rejected(String toolName) {
        return named(ToolExecuteResult.rejected("denied"), toolName);
    }

    private static ToolExecuteResult cancelled(String toolName) {
        return named(ToolExecuteResult.builder().code(0).status(ToolCallStatus.CANCELLED)
                .toolResultType(com.summit.core.tool.ToolResultType.NORMAL).toolOutput("stopped").build(), toolName);
    }

    private static ToolExecuteResult named(ToolExecuteResult result, String toolName) {
        result.setToolName(toolName);
        return result;
    }
}
