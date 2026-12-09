package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.summit.core.json.LenientJsonReader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The root half of a declared contract: which argument names the call may carry, and whether the
 * arguments have to be an object at all.
 */
class ToolArgumentsContractTest {

    @Test
    void aSchemaThatPromisesNothingHasNothingToEnforce() {
        assertEquals(ToolArgumentsContract.NONE, ToolArgumentsContract.from(null));
        assertEquals(ToolArgumentsContract.NONE, ToolArgumentsContract.from(parse("[]")));
        assertTrue(ToolArgumentsContract.NONE.violationsIn("").isEmpty());
        assertTrue(ToolArgumentsContract.NONE.violationsIn("bare text").isEmpty());
    }

    @Test
    void declaredNamesAreReadInDeclarationOrder() {
        ToolArgumentsContract contract = ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{"b":{"type":"string"},"a":{"type":"string"}}}
                """));

        assertEquals(List.of("b", "a"), contract.declaredNames());
        assertTrue(contract.additionalPropertiesAllowed());
    }

    @Test
    void anAbsentOrTrueAdditionalPropertiesKeywordKeepsTheObjectOpen() {
        assertTrue(ToolArgumentsContract.from(parse("{\"type\":\"object\",\"properties\":{}}"))
                .additionalPropertiesAllowed());
        assertTrue(ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{},"additionalProperties":true}
                """)).additionalPropertiesAllowed());
        assertFalse(ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{},"additionalProperties":false}
                """)).additionalPropertiesAllowed());
    }

    @Test
    void aClosedObjectReportsEveryUndeclaredNameInCallOrder() {
        ToolArgumentsContract contract = ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{"path":{"type":"string"}},"additionalProperties":false}
                """));

        assertEquals(List.of("arguments must not carry undeclared names [two, one]; "
                        + "this tool declares [path]"),
                contract.violationsIn("{\"path\":\"a.txt\",\"two\":2,\"one\":1}"));
    }

    @Test
    void anOpenObjectAcceptsUndeclaredNames() {
        ToolArgumentsContract contract = ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{"path":{"type":"string"}}}
                """));

        assertTrue(contract.violationsIn("{\"path\":\"a.txt\",\"extra\":1}").isEmpty());
    }

    @Test
    void blankArgumentsReadAsAnEmptyObject() {
        ToolArgumentsContract closed = ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{},"additionalProperties":false}
                """));

        assertTrue(closed.violationsIn(null).isEmpty());
        assertTrue(closed.violationsIn("").isEmpty());
        assertTrue(closed.violationsIn("   ").isEmpty());
    }

    @Test
    void aNonObjectCallIsRejectedOnlyWhereTheSchemaNeedsOne() {
        assertEquals(List.of("arguments must be a JSON object"),
                ToolArgumentsContract.from(parse("""
                        {"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}
                        """)).violationsIn("[1,2]"));
        assertEquals(List.of("arguments must be a JSON object"),
                ToolArgumentsContract.from(parse("""
                        {"type":"object","properties":{},"additionalProperties":false}
                        """)).violationsIn("not json at all"));
        assertTrue(ToolArgumentsContract.from(parse("{\"type\":\"object\",\"properties\":{}}"))
                .violationsIn("not json at all").isEmpty(),
                "a tool that needs no object may be called with text its executor parses");
    }

    @Test
    void propertyViolationsAreReportedAlongsideRootOnes() {
        ToolArgumentsContract contract = ToolArgumentsContract.from(parse("""
                {"type":"object","properties":{"mode":{"type":"string","enum":["read"]}},
                 "additionalProperties":false}
                """));

        assertEquals(List.of("arguments must not carry undeclared names [extra]; this tool declares [mode]",
                        "mode must be one of [read] but was write"),
                contract.violationsIn("{\"mode\":\"write\",\"extra\":1}"));
    }

    private static JsonNode parse(String schema) {
        return LenientJsonReader.readTree(schema);
    }
}
