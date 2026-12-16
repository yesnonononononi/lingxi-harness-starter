package com.summit.core.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The finish entry is a framework constant rather than a registered tool: its declaration, the call
 * it accepts, and the result the loop acts on.
 */
class ExecutionFinishToolTest {

    @Test
    void theDefinitionIsTheFrameworkFinishEntry() {
        ToolDefinition<ToolExecutor> definition = ExecutionFinishTool.definition();

        assertEquals(ExecutionFinishTool.NAME, definition.name());
        assertEquals(ToolExecutionMode.EXCLUSIVE, definition.executionMode(),
                "a call that ends the run must be the only call of its batch");
        assertEquals(ConcurrentPolicy.CONCURRENT, definition.concurrentPolicy());
        assertTrue(definition.readOnly(), "ending the run has no side effect");
        assertTrue(definition.visibleToModel(null), "a kernel tool needs no whitelist entry");
        assertFalse(definition.executor().requiresWorkspace(), "ending the run needs no workspace");
    }

    /**
     * The schema leaves the root open and requires nothing, so a model that is done always reaches
     * the executor instead of being sent back to work by the argument contract.
     */
    @Test
    void theSchemaAcceptsTheCallsAModelActuallyMakes() {
        ToolDefinition<ToolExecutor> definition = ExecutionFinishTool.definition();

        assertTrue(definition.argumentViolations("{}").isEmpty());
        assertTrue(definition.argumentViolations("{\"reason\":\"done\"}").isEmpty());
    }

    @Test
    void theCallAnswersWithTheFinishResultTheLoopActsOn() {
        ToolExecuteResult result = ExecutionFinishTool.definition().executor()
                .execute(ToolExecution.builder().executionId("e-1").args("{}").build());

        assertTrue(result.isSuccess());
        assertTrue(result.isFinish());
        assertEquals(ToolResultType.FINISH, result.getToolResultType());
        assertEquals(ExecutionFinishTool.OUTPUT, result.getToolOutput());
    }
}
