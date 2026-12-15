package com.summit.core.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the fail-safe admission rules for the two orthogonal tool declarations:
 * {@link ConcurrentPolicy} (batch concurrency) and {@code hasSideEffects} (read-only status).
 */
class ConcurrentPolicyAdmissionTest {

    @Test
    void missingDeclarationsDefaultToSerialAndWithSideEffects() {
        ToolDefinition<ToolExecutor> definition = definition(null, null);

        assertEquals(ConcurrentPolicy.SERIAL, definition.concurrentPolicy());
        assertTrue(definition.hasSideEffects());
        assertFalse(definition.allowConcurrent());
        assertFalse(definition.readOnly());
    }

    @Test
    void allFourCombinationsOfConcurrencyAndSideEffectsAreIndependent() {
        ToolDefinition<ToolExecutor> serialMutating = definition(ConcurrentPolicy.SERIAL, true);
        assertFalse(serialMutating.allowConcurrent());
        assertTrue(serialMutating.hasSideEffects());
        assertFalse(serialMutating.readOnly());

        ToolDefinition<ToolExecutor> serialReadOnly = definition(ConcurrentPolicy.SERIAL, false);
        assertFalse(serialReadOnly.allowConcurrent());
        assertFalse(serialReadOnly.hasSideEffects());
        assertTrue(serialReadOnly.readOnly());

        ToolDefinition<ToolExecutor> concurrentMutating = definition(ConcurrentPolicy.CONCURRENT, true);
        assertTrue(concurrentMutating.allowConcurrent());
        assertTrue(concurrentMutating.hasSideEffects());
        assertFalse(concurrentMutating.readOnly());

        ToolDefinition<ToolExecutor> concurrentReadOnly = definition(ConcurrentPolicy.CONCURRENT, false);
        assertTrue(concurrentReadOnly.allowConcurrent());
        assertFalse(concurrentReadOnly.hasSideEffects());
        assertTrue(concurrentReadOnly.readOnly());
    }

    private ToolDefinition<ToolExecutor> definition(ConcurrentPolicy policy, Boolean hasSideEffects) {
        return ToolDefinition.<ToolExecutor>builder()
                .id("id").name("tool").description("tool")
                .parametersJsonSchema("{\"type\":\"object\",\"properties\":{}}")
                .executor(execution -> ToolExecuteResult.success("ok"))
                .maxOutput(100).timeout(5_000L)
                .concurrentPolicy(policy)
                .hasSideEffects(hasSideEffects)
                .build();
    }
}
