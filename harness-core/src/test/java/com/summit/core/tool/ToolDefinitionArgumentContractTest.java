package com.summit.core.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The judgements every pre-execution check asks: which declared argument contracts a call broke.
 * The schema is the declaration, so each case starts from the schema a tool would actually publish.
 */
class ToolDefinitionArgumentContractTest {

    @Test
    void aToolThatRequiresNothingNeverRejectsJunkArguments() {
        ToolDefinition<?> tool = definition("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}");

        assertTrue(tool.argumentViolations("").isEmpty());
        assertTrue(tool.argumentViolations("not json at all").isEmpty());
    }

    @Test
    void absentBlankAndNullValuesBreakARequiredContract() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("path is required and must not be empty", "mode is required and must not be empty"),
                tool.argumentViolations("{}"));
        assertEquals(List.of("path is required and must not be empty"),
                tool.argumentViolations("{\"path\":\"  \",\"mode\":\"read\"}"));
        assertEquals(List.of("path is required and must not be empty", "mode is required and must not be empty"),
                tool.argumentViolations("{\"path\":null,\"mode\":null}"));
    }

    @Test
    void aValueOutsideTheDeclaredEnumIsRejected() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("mode must be one of [read, write] but was append"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"append\"}"));
        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"write\"}").isEmpty());
    }

    @Test
    void collectionBoundsAndUniquenessAreEnforced() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("paths must contain at least 1 item(s)"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[]}"));
        assertEquals(List.of("paths must not repeat items"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[\"a\",\"a\"]}"));
        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[\"a\",\"b\"]}").isEmpty());
    }

    @Test
    void anOptionalArgumentThatIsAbsentIsNotAViolation() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\"}").isEmpty());
    }

    @Test
    void argumentsThatAreNotAnObjectCannotKeepARequiredContract() {
        assertEquals(List.of("arguments must be a JSON object"),
                definition(SCHEMA).argumentViolations("[1,2]"));
    }

    @Test
    void lenientlyFormattedArgumentsCount() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertTrue(tool.argumentViolations("```json\n{\"path\": 'a.txt', \"mode\": \"read\",}\n```").isEmpty());
    }

    private static ToolDefinition<ToolExecutor> definition(String schema) {
        return ToolDefinition.<ToolExecutor>builder()
                .id("t").name("t").description("test").maxOutput(100).timeout(0L)
                .parametersJsonSchema(schema)
                .executor(exec -> ToolExecuteResult.success("ok"))
                .build();
    }

    /** Required strings with an enum, and a collection that must not be empty. */
    private static final String SCHEMA = """
            {"type":"object","properties":{
              "path":{"type":"string"},
              "mode":{"type":"string","enum":["read","write"]},
              "paths":{"type":"array","items":{"type":"string"},"minItems":1,"uniqueItems":true}
            },"required":["path","mode"]}
            """;
}
