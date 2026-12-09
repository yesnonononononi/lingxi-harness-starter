package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.anno.Tool;
import com.summit.core.anno.type.ArrayValue;
import com.summit.core.anno.type.BooleanValue;
import com.summit.core.anno.type.IntegerValue;
import com.summit.core.anno.type.NumberValue;
import com.summit.core.anno.type.ObjectValue;
import com.summit.core.anno.type.OptionalBoolean;
import com.summit.core.anno.type.ScalarType;
import com.summit.core.anno.type.StringValue;
import com.summit.core.anno.type.ToolProperty;
import com.summit.core.anno.type.Value;
import com.summit.core.anno.type.ValueType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class StructuredToolSchemaTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AnnotationToolDefinitionFactory factory = new AnnotationToolDefinitionFactory(mapper);

    @Test
    void rendersEveryDeclaredConstraintAndNothingElse() throws Exception {
        JsonNode schema = parse(Complete.class);
        assertEquals(mapper.readTree("""
                {"type":"object","properties":{
                  "text":{"type":"string","description":"Text","minLength":0,"maxLength":8,
                    "enum":["","abc"]},
                  "fixedText":{"type":"string","const":"abc"},
                  "count":{"type":"integer","minimum":0,"maximum":20,"enum":[0,2,20]},
                  "fixedCount":{"type":"integer","const":2},
                  "ratio":{"type":"number","minimum":0.0,"maximum":1.0,"enum":[0.0,0.5,1.0]},
                  "fixedRatio":{"type":"number","const":0.5},
                  "flag":{"type":"boolean","const":true},
                  "items":{"type":"array","items":{"type":"integer"},"minItems":0,"maxItems":3,"uniqueItems":false},
                  "plain":{"type":"string"},"enabled":{"type":"boolean"},
                  "texts":{"type":"array","items":{"type":"string"}},
                  "numbers":{"type":"array","items":{"type":"number"},"uniqueItems":true},
                  "flags":{"type":"array","items":{"type":"boolean"}},
                  "limit":{"type":"integer","minimum":-9223372036854775808,"maximum":9223372036854775807}
                },"required":["text","count"],"additionalProperties":false}
                """), schema);
    }

    /**
     * The invariant that makes the annotation surface trustworthy: everything the builder can emit is
     * a keyword the contract enforces. A new annotation property that reaches the schema without a
     * matching rule fails here rather than reaching a model as an unkept promise.
     */
    @Test
    void everyEmittedKeywordIsEnforced() throws Exception {
        Set<String> emitted = emittedKeywords(parse(Complete.class));

        assertEquals(new TreeSet<>(emitted), new TreeSet<>(ToolArgumentContract.ENFORCED_KEYWORDS),
                "the complete fixture must exercise every enforced keyword");
        assertTrue(ToolArgumentContract.ENFORCED_KEYWORDS.containsAll(emitted),
                "unregistered keywords were emitted: " + difference(emitted));
    }

    @Test
    void explicitOpenObjectAndBooleanTrueArePreserved() throws Exception {
        JsonNode schema = parse(Open.class);
        assertTrue(schema.path("additionalProperties").booleanValue());
        assertFalse(schema.at("/properties/flag/const").booleanValue());
        assertFalse(schema.has("required"));
    }

    @ParameterizedTest
    @MethodSource("invalidDeclarations")
    void invalidDeclarationsIdentifyTheirTool(Class<?> declaration) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> parse(declaration));
        assertTrue(error.getMessage().contains(declaration.getAnnotation(Tool.class).id()));
    }

    /**
     * Every keyword the builder emitted, with the array's item type folded into {@code items.type}
     * so one entry in the enforced set covers both. {@code description} is the one member the
     * framework only shows to the model, and structural containers are walked rather than counted.
     */
    private static Set<String> emittedKeywords(JsonNode schema) {
        Set<String> keywords = new LinkedHashSet<>();
        schema.fieldNames().forEachRemaining(name -> collect(name, schema.get(name), keywords));
        schema.path("properties").properties().forEach(property ->
                property.getValue().fieldNames().forEachRemaining(
                        name -> collect(name, property.getValue().get(name), keywords)));
        return keywords;
    }

    private static void collect(String name, JsonNode value, Set<String> keywords) {
        switch (name) {
            case "description", "properties" -> { }
            case "items" -> value.fieldNames().forEachRemaining(child -> {
                if (!"description".equals(child)) {
                    keywords.add("items." + child);
                }
            });
            default -> keywords.add(name);
        }
    }

    private static Set<String> difference(Set<String> emitted) {
        Set<String> unregistered = new LinkedHashSet<>(emitted);
        unregistered.removeAll(ToolArgumentContract.ENFORCED_KEYWORDS);
        return unregistered;
    }

    private JsonNode parse(Class<?> declaration) throws Exception {
        ToolDefinition<AnnotationToolDefinitionFactoryTest.TestExecutor> definition = factory.create(
                declaration.getAnnotation(Tool.class), new AnnotationToolDefinitionFactoryTest.TestExecutor());
        return mapper.readTree(definition.parametersJsonSchema());
    }

    @Tool(id = "complete", name = "complete", description = "All constraints", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = {
                    @ToolProperty(key = "text", value = @Value(type = ValueType.STRING, description = "Text",
                            stringValue = @StringValue(minLength = 0, maxLength = 8, enums = {"", "abc"}))),
                    @ToolProperty(key = "fixedText", value = @Value(type = ValueType.STRING,
                            stringValue = @StringValue(constValue = "abc"))),
                    @ToolProperty(key = "count", value = @Value(type = ValueType.INTEGER,
                            integerValue = @IntegerValue(minimum = 0, maximum = 20, enums = {0,2,20}))),
                    @ToolProperty(key = "fixedCount", value = @Value(type = ValueType.INTEGER,
                            integerValue = @IntegerValue(constValue = 2))),
                    @ToolProperty(key = "ratio", value = @Value(type = ValueType.NUMBER,
                            numberValue = @NumberValue(minimum = 0, maximum = 1, enums = {0,0.5,1}))),
                    @ToolProperty(key = "fixedRatio", value = @Value(type = ValueType.NUMBER,
                            numberValue = @NumberValue(constValue = 0.5))),
                    @ToolProperty(key = "flag", value = @Value(type = ValueType.BOOLEAN,
                            booleanValue = @BooleanValue(constValue = OptionalBoolean.TRUE))),
                    @ToolProperty(key = "items", value = @Value(type = ValueType.ARRAY,
                            arrayValue = @ArrayValue(itemType = ScalarType.INTEGER, minItems = 0, maxItems = 3, uniqueItems = OptionalBoolean.FALSE))),
                    @ToolProperty(key = "plain", value = @Value(type = ValueType.STRING)),
                    @ToolProperty(key = "enabled", value = @Value(type = ValueType.BOOLEAN)),
                    @ToolProperty(key = "texts", value = @Value(type = ValueType.ARRAY)),
                    @ToolProperty(key = "numbers", value = @Value(type = ValueType.ARRAY,
                            arrayValue = @ArrayValue(itemType = ScalarType.NUMBER, uniqueItems = OptionalBoolean.TRUE))),
                    @ToolProperty(key = "flags", value = @Value(type = ValueType.ARRAY, arrayValue = @ArrayValue(itemType = ScalarType.BOOLEAN))),
                    @ToolProperty(key = "limit", value = @Value(type = ValueType.INTEGER,
                            integerValue = @IntegerValue(minimum = Long.MIN_VALUE, maximum = Long.MAX_VALUE)))
            }, required = {"text", "count"}, additionalProperties = OptionalBoolean.FALSE))
    static class Complete { }

    @Tool(id = "open", name = "open", description = "Explicit true", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "flag", value = @Value(type = ValueType.BOOLEAN,
                    booleanValue = @BooleanValue(constValue = OptionalBoolean.FALSE))),
                    additionalProperties = OptionalBoolean.TRUE))
    static class Open { }

    @Tool(id = "UnknownRequired", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(required = "missing"))
    static class UnknownRequired { }

    @Tool(id = "DuplicateRequired", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING)), required = {"x", "x"}))
    static class DuplicateRequired { }

    @Tool(id = "BlankKey", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = " ", value = @Value(type = ValueType.STRING))))
    static class BlankKey { }

    @Tool(id = "DuplicateKey", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = {@ToolProperty(key = "x", value = @Value(type = ValueType.STRING)), @ToolProperty(key = "x", value = @Value(type = ValueType.BOOLEAN))}))
    static class DuplicateKey { }

    @Tool(id = "InactiveString", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.INTEGER, stringValue = @StringValue(minLength = 1)))))
    static class InactiveString { }

    @Tool(id = "InactiveInteger", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, integerValue = @IntegerValue(minimum = 0)))))
    static class InactiveInteger { }

    @Tool(id = "InactiveNumber", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, numberValue = @NumberValue(minimum = 0)))))
    static class InactiveNumber { }

    @Tool(id = "InactiveBoolean", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, booleanValue = @BooleanValue(constValue = OptionalBoolean.FALSE)))))
    static class InactiveBoolean { }

    @Tool(id = "InactiveArray", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, arrayValue = @ArrayValue(minItems = 0)))))
    static class InactiveArray { }

    @Tool(id = "StringConstMany", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, stringValue = @StringValue(constValue = {"a","b"})))))
    static class StringConstMany { }

    @Tool(id = "StringNegative", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, stringValue = @StringValue(minLength = -2)))))
    static class StringNegative { }

    @Tool(id = "StringRange", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, stringValue = @StringValue(minLength = 2, maxLength = 1)))))
    static class StringRange { }

    @Tool(id = "StringEnumDuplicates", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, stringValue = @StringValue(enums = {"a","a"})))))
    static class StringEnumDuplicates { }

    @Tool(id = "ArrayNegative", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.ARRAY, arrayValue = @ArrayValue(maxItems = -2)))))
    static class ArrayNegative { }

    @Tool(id = "ArrayRange", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.ARRAY, arrayValue = @ArrayValue(minItems = 2, maxItems = 1)))))
    static class ArrayRange { }

    @Tool(id = "IntegerMany", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.INTEGER, integerValue = @IntegerValue(minimum = {0,1})))))
    static class IntegerMany { }

    @Tool(id = "IntegerRange", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.INTEGER, integerValue = @IntegerValue(minimum = 2, maximum = 1)))))
    static class IntegerRange { }

    @Tool(id = "IntegerEnumDuplicates", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.INTEGER, integerValue = @IntegerValue(enums = {1,1})))))
    static class IntegerEnumDuplicates { }

    @Tool(id = "NumberNaN", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.NUMBER, numberValue = @NumberValue(minimum = Double.NaN)))))
    static class NumberNaN { }

    @Tool(id = "NumberInfinite", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.NUMBER, numberValue = @NumberValue(enums = Double.POSITIVE_INFINITY)))))
    static class NumberInfinite { }

    @Tool(id = "NumberRange", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.NUMBER, numberValue = @NumberValue(minimum = 2, maximum = 1)))))
    static class NumberRange { }

    @Tool(id = "NumberEnumDuplicates", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.NUMBER, numberValue = @NumberValue(enums = {0.0,-0.0})))))
    static class NumberEnumDuplicates { }

    @Tool(id = "MixedRaw", name = "mixed", description = "Mixed declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parametersJsonSchema = "{}", parameters = @ObjectValue(additionalProperties = OptionalBoolean.FALSE))
    static class MixedRaw { }

    @Tool(id = "StringEnumAndConst", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.STRING, stringValue = @StringValue(enums = {"a"}, constValue = "a")))))
    static class StringEnumAndConst { }

    @Tool(id = "IntegerEnumAndConst", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.INTEGER, integerValue = @IntegerValue(enums = {1}, constValue = 1)))))
    static class IntegerEnumAndConst { }

    @Tool(id = "NumberEnumAndConst", name = "invalid", description = "Invalid declaration", executor = AnnotationToolDefinitionFactoryTest.TestExecutor.class,
            parameters = @ObjectValue(properties = @ToolProperty(key = "x", value = @Value(type = ValueType.NUMBER, numberValue = @NumberValue(enums = {1.0}, constValue = 1.0)))))
    static class NumberEnumAndConst { }

    static Stream<Class<?>> invalidDeclarations() {
        return Stream.of(UnknownRequired.class, DuplicateRequired.class, BlankKey.class, DuplicateKey.class, InactiveString.class, InactiveInteger.class, InactiveNumber.class, InactiveBoolean.class, InactiveArray.class, StringConstMany.class, StringNegative.class, StringRange.class, StringEnumDuplicates.class, StringEnumAndConst.class, ArrayNegative.class, ArrayRange.class, IntegerMany.class, IntegerRange.class, IntegerEnumDuplicates.class, IntegerEnumAndConst.class, NumberNaN.class, NumberInfinite.class, NumberRange.class, NumberEnumDuplicates.class, NumberEnumAndConst.class, MixedRaw.class);
    }
}
