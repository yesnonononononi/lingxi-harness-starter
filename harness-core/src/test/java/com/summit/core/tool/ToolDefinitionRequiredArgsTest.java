package com.summit.core.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The single judgement every pre-execution check asks: which required parameters a call failed to
 * supply.
 */
class ToolDefinitionRequiredArgsTest {

    @Test
    void aToolThatRequiresNothingIsNeverRejected() {
        assertTrue(definition(null).missingRequiredArgs("{}").isEmpty());
        assertTrue(definition(new String[0]).missingRequiredArgs("").isEmpty());
    }

    @Test
    void absentBlankAndNullValuesAreAllMissing() {
        ToolDefinition<?> tool = definition(new String[]{"path", "depth"});

        assertEquals(List.of("path", "depth"), tool.missingRequiredArgs(""));
        assertEquals(List.of("path", "depth"), tool.missingRequiredArgs("{\"path\":\"  \",\"depth\":null}"));
        assertEquals(List.of("path", "depth"), tool.missingRequiredArgs("not json at all"));
        assertEquals(List.of("depth"), tool.missingRequiredArgs("{\"path\":\"a.txt\"}"));
    }

    @Test
    void nonStringValuesAndSurroundingProseSatisfyTheRequirement() {
        ToolDefinition<?> tool = definition(new String[]{"depth"});

        assertTrue(tool.missingRequiredArgs("{\"depth\":0}").isEmpty());
        assertTrue(tool.missingRequiredArgs("{\"depth\":[1,2]}").isEmpty());
        assertTrue(tool.missingRequiredArgs("```json\n{\"depth\": 3}\n```").isEmpty());
    }

    @Test
    void argumentsThatAreNotAnObjectReadAsEveryRequirementMissing() {
        assertEquals(List.of("path"), definition(new String[]{"path"}).missingRequiredArgs("[1,2]"));
    }

    private static ToolDefinition<ToolExecutor> definition(String[] requiredArgs) {
        return ToolDefinition.<ToolExecutor>builder()
                .id("t").name("t").description("test").maxOutput(100).timeout(0L)
                .requiredArgs(requiredArgs)
                .executor(exec -> ToolExecuteResult.success("ok"))
                .build();
    }
}
