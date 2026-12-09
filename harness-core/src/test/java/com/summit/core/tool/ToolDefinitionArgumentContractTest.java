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
    void absentAndNullValuesBreakARequiredContract() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("path is required", "mode is required"),
                tool.argumentViolations("{}"));
        assertEquals(List.of("path is required", "mode is required"),
                tool.argumentViolations("{\"path\":null,\"mode\":null}"));
    }

    @Test
    void anExplicitlyEmptyStringSatisfiesRequiredBecauseEmptinessIsASeparatePromise() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertTrue(tool.argumentViolations("{\"path\":\"\",\"mode\":\"read\"}").isEmpty(),
                "a required argument may legitimately carry an empty string");
        // The same value is still refused by a tool that promised non-emptiness through minLength.
        ToolDefinition<?> nonEmpty = definition("""
                {"type":"object","properties":{"content":{"type":"string","minLength":1}},"required":["content"]}
                """);
        assertEquals(List.of("content must be at least 1 character(s) long"),
                nonEmpty.argumentViolations("{\"content\":\"\"}"));
        assertTrue(nonEmpty.argumentViolations("{\"content\":\"x\"}").isEmpty());
    }

    @Test
    void aValueOutsideTheDeclaredEnumIsRejected() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("mode must be one of [read, write] but was append"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"append\"}"));
        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"write\"}").isEmpty());
    }

    @Test
    void enumMembershipComparesJsonValuesRatherThanText() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{"count":{"type":"integer","enum":[1,2]}}}
                """);

        assertTrue(tool.argumentViolations("{\"count\":1}").isEmpty());
        assertTrue(tool.argumentViolations("{\"count\":1.0}").isEmpty());
        assertEquals(List.of("count must be of type integer"), tool.argumentViolations("{\"count\":\"1\"}"));
    }

    @Test
    void constAndEnumCombineAsAnIntersectionRatherThanAUnion() {
        ToolDefinition<?> fixed = definition("""
                {"type":"object","properties":{"flag":{"type":"boolean","const":true}}}
                """);
        assertTrue(fixed.argumentViolations("{\"flag\":true}").isEmpty());
        assertEquals(List.of("flag must be true but was false"), fixed.argumentViolations("{\"flag\":false}"));

        ToolDefinition<?> narrowed = definition("""
                {"type":"object","properties":{"count":{"type":"integer","enum":[0,2,20],"const":2}}}
                """);
        assertTrue(narrowed.argumentViolations("{\"count\":2}").isEmpty());
        assertEquals(List.of("count must be 2 but was 20"), narrowed.argumentViolations("{\"count\":20}"));

        ToolDefinition<?> contradictory = definition("""
                {"type":"object","properties":{"mode":{"type":"string","enum":["a"],"const":"b"}}}
                """);
        assertEquals(List.of("mode must be b but was a"), contradictory.argumentViolations("{\"mode\":\"a\"}"));
        assertEquals(List.of("mode must be one of [a] but was b"), contradictory.argumentViolations("{\"mode\":\"b\"}"));
    }

    @Test
    void collectionBoundsUniquenessAndItemTypesAreEnforced() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("paths must contain at least 1 item(s)"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[]}"));
        assertEquals(List.of("paths must not repeat items"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[\"a\",\"a\"]}"));
        assertEquals(List.of("paths[1] must be of type string"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[\"a\",1]}"));
        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":[\"a\",\"b\"]}").isEmpty());

        ToolDefinition<?> numericSet = definition("""
                {"type":"object","properties":{"values":{"type":"array","items":{"type":"number"},"uniqueItems":true}}}
                """);
        assertEquals(List.of("values must not repeat items"), numericSet.argumentViolations("{\"values\":[1,1.0]}"));
        assertEquals(List.of("values must not repeat items"), numericSet.argumentViolations("{\"values\":[0,-0.0]}"));
        assertTrue(numericSet.argumentViolations("{\"values\":[1,1.5]}").isEmpty());
    }

    @Test
    void anOptionalArgumentThatIsAbsentIsNotAViolation() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\"}").isEmpty());
    }

    @Test
    void aValueOfTheWrongTypeIsReportedOnceWithoutSecondaryNoise() {
        ToolDefinition<?> tool = definition(SCHEMA);

        assertEquals(List.of("paths must be of type array"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"mode\":\"read\",\"paths\":\"a.txt\"}"));
    }

    @Test
    void anIntegerIsDecidedByMathematicalValue() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{"limit":{"type":"integer"}}}
                """);

        assertTrue(tool.argumentViolations("{\"limit\":3}").isEmpty());
        assertTrue(tool.argumentViolations("{\"limit\":3.0}").isEmpty());
        assertEquals(List.of("limit must be of type integer"), tool.argumentViolations("{\"limit\":3.5}"));
        assertEquals(List.of("limit must be of type integer"), tool.argumentViolations("{\"limit\":\"3\"}"));
        assertEquals(List.of("limit must be of type integer"), tool.argumentViolations("{\"limit\":true}"));
    }

    @Test
    void lengthBoundsCountCodePointsAndJudgeAnEmptyString() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{
                  "note":{"type":"string","minLength":1,"maxLength":3}
                }}
                """);

        assertEquals(List.of("note must be at least 1 character(s) long"), tool.argumentViolations("{\"note\":\"\"}"));
        assertEquals(List.of("note must be at most 3 character(s) long"), tool.argumentViolations("{\"note\":\"abcd\"}"));
        assertTrue(tool.argumentViolations("{\"note\":\"😀😀😀\"}").isEmpty(), "a surrogate pair is one character");
        assertTrue(tool.argumentViolations("{}").isEmpty(), "an absent optional argument is not an empty string");
    }

    @Test
    void numericBoundsAreClosedIntervals() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{"ratio":{"type":"number","minimum":0,"maximum":1}}}
                """);

        assertTrue(tool.argumentViolations("{\"ratio\":0}").isEmpty());
        assertTrue(tool.argumentViolations("{\"ratio\":1}").isEmpty());
        assertEquals(List.of("ratio must be at least 0"), tool.argumentViolations("{\"ratio\":-0.1}"));
        assertEquals(List.of("ratio must be at most 1"), tool.argumentViolations("{\"ratio\":1.1}"));
    }

    @Test
    void aClosedObjectRejectsNamesTheSchemaNeverDeclared() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{"path":{"type":"string"}},"additionalProperties":false}
                """);

        assertEquals(List.of("arguments must not carry undeclared names [extra]; this tool declares [path]"),
                tool.argumentViolations("{\"path\":\"a.txt\",\"extra\":1}"));
        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\"}").isEmpty());
    }

    @Test
    void anOpenObjectIgnoresNamesTheSchemaNeverDeclared() {
        ToolDefinition<?> tool = definition("""
                {"type":"object","properties":{"path":{"type":"string"}}}
                """);

        assertTrue(tool.argumentViolations("{\"path\":\"a.txt\",\"extra\":1}").isEmpty());
    }

    @Test
    void aToolThatDeclaresNoPropertiesStillHonoursAClosedObject() {
        ToolDefinition<?> tool = definition("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");

        assertTrue(tool.argumentViolations("").isEmpty(), "no arguments at all is the same as an empty object");
        assertTrue(tool.argumentViolations("{}").isEmpty());
        assertEquals(List.of("arguments must not carry undeclared names [path]; this tool declares []"),
                tool.argumentViolations("{\"path\":\"a.txt\"}"));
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
