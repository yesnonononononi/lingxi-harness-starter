package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.anno.Tool;
import com.summit.core.anno.type.BooleanValue;
import com.summit.core.anno.type.IntegerValue;
import com.summit.core.anno.type.NumberValue;
import com.summit.core.anno.type.ObjectValue;
import com.summit.core.anno.type.OptionalBoolean;
import com.summit.core.anno.type.StringValue;
import com.summit.core.anno.type.ToolProperty;
import com.summit.core.anno.type.Value;
import com.summit.core.anno.type.ValueType;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnnotationToolDefinitionFactoryTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AnnotationToolDefinitionFactory factory = new AnnotationToolDefinitionFactory(mapper);

    @Test
    void preservesNestedSchemaConstraintsAndTheSuppliedExecutor() throws Exception {
        TestExecutor executor = new TestExecutor();
        ToolDefinition<TestExecutor> definition = factory.create(RawSchema.class.getAnnotation(Tool.class), executor);
        JsonNode schema = mapper.readTree(definition.parametersJsonSchema());

        assertSame(executor, definition.executor());
        assertEquals("schema-id", definition.id());
        assertEquals(17L, definition.timeout());
        assertEquals(123, definition.maxOutput());
        assertEquals(ConcurrentPolicy.SERIAL, definition.concurrentPolicy());
        assertTrue(definition.hasSideEffects());
        assertFalse(definition.readOnly());

        ToolDefinition<TestExecutor> concurrentReadOnly = factory.create(
                ConcurrentReadOnly.class.getAnnotation(Tool.class), new TestExecutor());
        assertEquals(ConcurrentPolicy.CONCURRENT, concurrentReadOnly.concurrentPolicy());
        assertFalse(concurrentReadOnly.hasSideEffects());
        assertTrue(concurrentReadOnly.readOnly());
        assertEquals(mapper.readTree("[\"read\",\"write\"]"), schema.at("/properties/action/enum"));
        assertEquals("string", schema.at("/properties/paths/items/type").asText());
        assertEquals(1, schema.at("/properties/paths/minItems").asInt());
        assertFalse(schema.at("/properties/background/default").asBoolean(true));
        assertFalse(schema.path("additionalProperties").asBoolean(true));
        assertEquals(mapper.readTree("[\"action\",\"paths\"]"), schema.path("required"));
    }

    @Test
    void contractsAreDerivedFromTheEmittedSchemaWhicheverWayItWasDeclared() {
        ToolDefinition<TestExecutor> structured = factory.create(StructuredRequired.class.getAnnotation(Tool.class), new TestExecutor());
        assertEquals(List.of("path must be one of [read, write] but was append"),
                structured.argumentViolations("{\"path\":\"append\"}"),
                "a structured enum declaration is enforced, not merely shown to the model");

        ToolDefinition<TestExecutor> raw = factory.create(RawSchema.class.getAnnotation(Tool.class), new TestExecutor());
        assertEquals(List.of("action is required", "paths is required"),
                raw.argumentViolations("{}"),
                "a raw schema declaration is enforced by the same rule");

        ToolDefinition<TestExecutor> none = factory.create(DefaultSchema.class.getAnnotation(Tool.class), new TestExecutor());
        assertTrue(none.argumentViolations("{\"anything\":1}").isEmpty(),
                "a tool that declares nothing has nothing to enforce");
    }

    @Test
    void malformedSchemaReportsTheToolIdAndRetainsTheParserFailure() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> factory.create(MalformedSchema.class.getAnnotation(Tool.class), new TestExecutor()));

        assertTrue(error.getMessage().contains("malformed-id"));
        assertNotNull(error.getCause());
    }

    @Test
    void schemaMustBeAnObject() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> factory.create(ArraySchema.class.getAnnotation(Tool.class), new TestExecutor()));

        assertTrue(error.getMessage().contains("array-id"));
    }

    @Test
    void trailingContentCannotBeSilentlyDiscarded() {
        assertThrows(IllegalArgumentException.class,
                () -> factory.create(TrailingSchema.class.getAnnotation(Tool.class), new TestExecutor()));
    }

    @Test
    void rawSchemaCannotSilentlyIgnoreStructuredProperties() {
        assertThrows(IllegalArgumentException.class,
                () -> factory.create(MixedProperties.class.getAnnotation(Tool.class), new TestExecutor()));
    }

    @Test
    void rawSchemaCannotSilentlyIgnoreAdditionalProperties() {
        assertThrows(IllegalArgumentException.class,
                () -> factory.create(MixedExtras.class.getAnnotation(Tool.class), new TestExecutor()));
    }

    @Test
    void defaultAndExplicitEmptyParametersUseTheObjectBuilder() throws Exception {
        for (Class<?> declaration : new Class<?>[]{DefaultSchema.class, EmptySchema.class}) {
            ToolDefinition<TestExecutor> definition = factory.create(declaration.getAnnotation(Tool.class), new TestExecutor());
            assertEquals(mapper.readTree("{\"type\":\"object\",\"properties\":{}}"),
                    mapper.readTree(definition.parametersJsonSchema()));
        }
    }

    @Test
    void removedLegacySchemaAttributesCannotBeDeclared() {
        for (String name : new String[]{"props", "others", "type"}) {
            assertThrows(NoSuchMethodException.class, () -> Tool.class.getDeclaredMethod(name));
        }
    }

    /**
     * The annotation surface keeps only constraints the framework can pay out. A keyword that would
     * reach the model as an unkept promise must be declared as raw JSON instead, so these members
     * are gone rather than merely documented as advisory.
     */
    @Test
    void unenforceableAnnotationMembersAreAbsent() {
        for (String name : new String[]{"pattern", "format", "defaultValue"}) {
            assertThrows(NoSuchMethodException.class, () -> StringValue.class.getDeclaredMethod(name), name);
        }
        for (String name : new String[]{"exclusiveMinimum", "exclusiveMaximum", "multiple", "defaultValue"}) {
            assertThrows(NoSuchMethodException.class, () -> IntegerValue.class.getDeclaredMethod(name), name);
            assertThrows(NoSuchMethodException.class, () -> NumberValue.class.getDeclaredMethod(name), name);
        }
        assertThrows(NoSuchMethodException.class, () -> BooleanValue.class.getDeclaredMethod("defaultValue"));
    }

    @Test
    void retiredAnnotationTypesAreAbsentFromTheArtifact() {
        for (String name : new String[]{"ToolArgument", "ToolProperty", "OtherProperty"}) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName("com.summit.core.anno." + name));
        }
    }

    @Test
    void rawSchemaCannotSilentlyIgnoreRequiredNames() {
        assertThrows(IllegalArgumentException.class,
                () -> factory.create(MixedRequired.class.getAnnotation(Tool.class), new TestExecutor()));
    }

    @Tool(id = "default", name = "default", description = "Default object", executor = TestExecutor.class)
    static class DefaultSchema { }

    @Tool(id = "empty", name = "empty", description = "Explicit empty object", executor = TestExecutor.class,
            parameters = @ObjectValue)
    static class EmptySchema { }

    @Tool(id = "mixed-required", name = "mixed_required", description = "Ambiguous required names", executor = TestExecutor.class,
            parametersJsonSchema = "{}", parameters = @ObjectValue(required = "ignored"))
    static class MixedRequired { }

    @Tool(id = "schema-id", name = "schema_tool", description = "Complete schema",
            executor = TestExecutor.class, timeout = 17L, maxOutput = 123,
            concurrentPolicy = ConcurrentPolicy.SERIAL,
            parametersJsonSchema = """
                    {"type":"object","properties":{
                      "action":{"type":"string","enum":["read","write"]},
                      "paths":{"type":"array","items":{"type":"string"},"minItems":1},
                      "background":{"type":"boolean","default":false}
                    },"required":["action","paths"],"additionalProperties":false}
                    """)
    static class RawSchema {
    }

    @Tool(id = "structured-required", name = "structured_required", description = "Structured required",
            executor = TestExecutor.class,
            parameters = @ObjectValue(required = "path",
                    properties = @ToolProperty(key = "path", value = @Value(type = ValueType.STRING,
                            stringValue = @StringValue(enums = {"read", "write"})))))
    static class StructuredRequired {
    }

    @Tool(id = "malformed-id", name = "malformed", description = "Malformed schema",
            executor = TestExecutor.class, parametersJsonSchema = "{\"type\":\"object\",}")
    static class MalformedSchema {
    }

    @Tool(id = "array-id", name = "array", description = "Wrong root",
            executor = TestExecutor.class, parametersJsonSchema = "[]")
    static class ArraySchema {
    }

    @Tool(id = "trailing-id", name = "trailing", description = "Trailing content",
            executor = TestExecutor.class, parametersJsonSchema = "{\"type\":\"object\"} true")
    static class TrailingSchema {
    }

    @Tool(id = "mixed-props", name = "mixed_props", description = "Ambiguous schema",
            executor = TestExecutor.class, parametersJsonSchema = "{}",
            parameters = @ObjectValue(properties = @ToolProperty(key = "path", value = @Value(type = ValueType.STRING))))
    static class MixedProperties {
    }

    @Tool(id = "mixed-extras", name = "mixed_extras", description = "Ambiguous extras",
            executor = TestExecutor.class, parametersJsonSchema = "{}",
            parameters = @ObjectValue(additionalProperties = OptionalBoolean.FALSE))
    static class MixedExtras {
    }

    @Tool(id = "concurrent-ro-id", name = "concurrent_ro", description = "Concurrent read-only",
            executor = TestExecutor.class, concurrentPolicy = ConcurrentPolicy.CONCURRENT, hasSideEffects = false)
    static class ConcurrentReadOnly {
    }

    public static class TestExecutor implements ToolExecutor {
        @Override
        public @NonNull ToolExecuteResult execute(ToolExecution execution) {
            return ToolExecuteResult.success("managed executor");
        }
    }
}
