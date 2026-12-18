package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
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
}
