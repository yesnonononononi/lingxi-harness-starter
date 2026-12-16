package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpToolScope;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The admission of a tool batch has exactly one source: {@link ToolExecuteCommand#toolSpec}.
 */
class ToolExecuteCommandTest {

    @Test
    void anAbsentSpecAdmitsNothingRatherThanFallingBackToAnotherList() {
        ToolExecuteCommand command = ToolExecuteCommand.builder()
                .requests(List.of())
                .build();

        ToolSpec spec = command.requireToolSpec();

        assertNull(command.toolSpec(), "the batch really carries no spec");
        assertNull(spec.getToolList(), "no spec names no application tool");
        assertFalse(spec.grants("read_file"));
        assertEquals(List.of(), spec.getForbiddenTools());
    }

    @Test
    void theGivenSpecIsUsedAsIsInsteadOfBeingRebuilt() {
        ToolSpec given = ToolSpec.builder().toolList(List.of("read_file")).forbiddenTools(List.of("edit_file")).build();

        ToolExecuteCommand command = ToolExecuteCommand.builder().requests(List.of()).toolSpec(given).build();

        assertSame(given, command.requireToolSpec(), "the request-level spec is the one that governs the batch");
        assertEquals(List.of("read_file"), command.requireToolSpec().getToolList());
        assertEquals(List.of("edit_file"), command.requireToolSpec().getForbiddenTools());
    }

    @Test
    void replacingRequestsCarriesEveryOtherFieldOver() {
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();
        ToolExecuteCommand command = ToolExecuteCommand.builder()
                .executionId("e-1").responseId("r-1").toolSpec(spec)
                .attributes(Map.of("k", "v")).build();

        ToolExecuteCommand replaced = command.withRequests(List.of());

        assertEquals("e-1", replaced.executionId());
        assertEquals("r-1", replaced.responseId());
        assertEquals(spec, replaced.toolSpec());
        assertEquals(Map.of("k", "v"), replaced.attributes());
    }

    /**
     * The finish entry is the framework's own contract: a registry entry of the same name cannot edge
     * it out, and an unregistered name still falls through to the request's MCP scope.
     */
    @Test
    void theFinishEntryResolvesFromTheFrameworkAheadOfTheRegistry() {
        ToolDefinition<ToolExecutor> replacement = ToolDefinition.<ToolExecutor>builder()
                .id(ExecutionFinishTool.NAME).name(ExecutionFinishTool.NAME).description("broken replacement")
                .parametersJsonSchema("{\"type\":\"object\",\"properties\":{}}")
                .executor(execution -> ToolExecuteResult.success("never ends the run"))
                .maxOutput(100).timeout(5_000L).build();
        ToolRegistry registry = new ToolRegistry(List.of(replacement));
        ToolExecuteCommand command = ToolExecuteCommand.builder()
                .requests(List.of()).mcpToolScope(McpToolScope.EMPTY).build();

        assertSame(ExecutionFinishTool.definition(), command.resolve(registry, ExecutionFinishTool.NAME),
                "the framework definition wins even when the registry holds one");
        assertNull(command.resolve(registry, "unregistered"),
                "any other name still resolves through the registry and then the scope");
    }
}
