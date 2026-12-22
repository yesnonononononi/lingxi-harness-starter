package com.summit.core.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.summit.core.anno.type.ArrayValue;
import com.summit.core.anno.type.BooleanValue;
import com.summit.core.anno.type.IntegerValue;
import com.summit.core.anno.type.NumberValue;
import com.summit.core.anno.type.ObjectValue;
import com.summit.core.anno.type.OptionalBoolean;
import com.summit.core.anno.type.StringValue;
import com.summit.core.anno.type.ToolProperty;
import com.summit.core.anno.type.Value;

import java.lang.annotation.Annotation;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Builds the parameter schema an annotation declares, rejecting ambiguous declarations before they
 * can silently lose constraints.
 *
 * <p>It emits only keywords {@link ToolArgumentContract#ENFORCED_KEYWORDS} names, so nothing here
 * can promise the model something the framework will not check. A test holds that line: adding an
 * emission without first teaching the contract to enforce it fails the build.</p>
 */
final class ToolParameterSchemaBuilder {
    private final ObjectMapper mapper;
    private final String toolId;

    ToolParameterSchemaBuilder(ObjectMapper mapper, String toolId) {
        this.mapper = mapper;
        this.toolId = toolId;
    }

    ObjectNode build(ObjectValue root) {
        ObjectNode schema = mapper.createObjectNode().put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        Set<String> names = new HashSet<>();
        for (ToolProperty property : root.properties()) {
            check(!property.key().isBlank() && names.add(property.key()), "parameters", "property keys must be nonblank and unique");
            properties.set(property.key(), buildValue(property.value(), "parameters." + property.key()));
        }
        if (root.required().length != 0) {
            ArrayNode required = schema.putArray("required");
            Set<String> requiredNames = new HashSet<>();
            for (String name : root.required()) {
                check(names.contains(name) && requiredNames.add(name), "parameters.required", "names must be declared and unique");
                required.add(name);
            }
        }
        putBoolean(schema, "additionalProperties", root.additionalProperties());
        return schema;
    }

    private ObjectNode buildValue(Value value, String path) {
        ObjectNode schema = mapper.createObjectNode().put("type", value.type().name().toLowerCase(Locale.ROOT));
        if (!value.description().isEmpty()) {
            schema.put("description", value.description());
        }
        checkInactive(value.stringValue(), "STRING", value, path);
        checkInactive(value.integerValue(), "INTEGER", value, path);
        checkInactive(value.numberValue(), "NUMBER", value, path);
        checkInactive(value.booleanValue(), "BOOLEAN", value, path);
        checkInactive(value.arrayValue(), "ARRAY", value, path);
        switch (value.type()) {
            case STRING -> buildString(schema, value.stringValue(), path);
            case INTEGER -> buildInteger(schema, value.integerValue(), path);
            case NUMBER -> buildNumber(schema, value.numberValue(), path);
            case BOOLEAN -> {
                BooleanValue constraints = value.booleanValue();
                putBoolean(schema, "const", constraints.constValue());
            }
            case ARRAY -> {
                ArrayValue constraints = value.arrayValue();
                schema.putObject("items").put("type", constraints.itemType().name().toLowerCase(Locale.ROOT));
                putLimits(schema, new Limits("minItems", constraints.minItems(), "maxItems", constraints.maxItems()), path);
                putBoolean(schema, "uniqueItems", constraints.uniqueItems());
            }
        }
        return schema;
    }

    private void checkInactive(Annotation constraints, String activeType, Value value, String path) {
        if (value.type().name().equals(activeType)) {
            return;
        }
        String member = activeType.toLowerCase(Locale.ROOT) + "Value";
        try {
            check(constraints.equals(Value.class.getDeclaredMethod(member).getDefaultValue()), path,
                    member + " must remain at its defaults when type is " + value.type());
        } catch (NoSuchMethodException error) {
            throw new IllegalStateException(error);
        }
    }

    private void buildString(ObjectNode schema, StringValue value, String path) {
        putLimits(schema, new Limits("minLength", value.minLength(), "maxLength", value.maxLength()), path);
        check(value.constValue().length <= 1, path, "const accepts at most one value");
        check(value.enums().length == 0 || value.constValue().length == 0, path, "cannot combine enum with const");
        if (value.constValue().length == 1) {
            schema.put("const", value.constValue()[0]);
        }
        if (value.enums().length != 0) {
            ArrayNode values = schema.putArray("enum");
            Set<String> unique = new HashSet<>();
            for (String entry : value.enums()) {
                check(unique.add(entry), path + ".enum", "values must be unique");
                values.add(entry);
            }
        }
    }

    private void buildInteger(ObjectNode schema, IntegerValue value, String path) {
        check(value.enums().length == 0 || value.constValue().length == 0, path, "cannot combine enum with const");
        putLong(schema, "minimum", value.minimum(), path);
        putLong(schema, "maximum", value.maximum(), path);
        putLong(schema, "const", value.constValue(), path);
        if (value.enums().length != 0) {
            ArrayNode values = schema.putArray("enum");
            Set<Long> unique = new HashSet<>();
            for (long entry : value.enums()) {
                check(unique.add(entry), path + ".enum", "values must be unique");
                values.add(entry);
            }
        }
        checkNumericRange(schema, path);
    }

    private void buildNumber(ObjectNode schema, NumberValue value, String path) {
        check(value.enums().length == 0 || value.constValue().length == 0, path, "cannot combine enum with const");
        putDouble(schema, "minimum", value.minimum(), path);
        putDouble(schema, "maximum", value.maximum(), path);
        putDouble(schema, "const", value.constValue(), path);
        if (value.enums().length != 0) {
            ArrayNode values = schema.putArray("enum");
            Set<BigDecimal> unique = new HashSet<>();
            for (double entry : value.enums()) {
                check(Double.isFinite(entry), path + ".enum", "numbers must be finite");
                check(unique.add(BigDecimal.valueOf(entry).stripTrailingZeros()), path + ".enum", "values must be unique");
                values.add(entry);
            }
        }
        checkNumericRange(schema, path);
    }

    private void putLong(ObjectNode schema, String keyword, long[] values, String path) {
        check(values.length <= 1, path + "." + keyword, "accepts at most one value");
        if (values.length == 1) {
            schema.put(keyword, values[0]);
        }
    }

    private void putDouble(ObjectNode schema, String keyword, double[] values, String path) {
        check(values.length <= 1, path + "." + keyword, "accepts at most one value");
        if (values.length == 1) {
            check(Double.isFinite(values[0]), path + "." + keyword, "numbers must be finite");
            schema.put(keyword, values[0]);
        }
    }

    private void checkNumericRange(ObjectNode schema, String path) {
        if (schema.has("minimum") && schema.has("maximum")) {
            check(schema.get("minimum").decimalValue().compareTo(schema.get("maximum").decimalValue()) <= 0,
                    path, "numeric bounds must allow a nonempty range");
        }
    }

    private void putLimits(ObjectNode schema, Limits limits, String path) {
        check(limits.minimum() >= -1 && limits.maximum() >= -1, path,
                "length and item limits must be -1 or nonnegative");
        check(limits.minimum() == -1 || limits.maximum() == -1 || limits.minimum() <= limits.maximum(), path,
                "minimum must not exceed maximum");
        if (limits.minimum() != -1) {
            schema.put(limits.lowerKeyword(), limits.minimum());
        }
        if (limits.maximum() != -1) {
            schema.put(limits.upperKeyword(), limits.maximum());
        }
    }

    /** One pair of length or item bounds together with the keywords they are published under. */
    private record Limits(String lowerKeyword, int minimum, String upperKeyword, int maximum) {
    }

    private void putBoolean(ObjectNode schema, String keyword, OptionalBoolean value) {
        if (value != OptionalBoolean.UNSET) {
            schema.put(keyword, value == OptionalBoolean.TRUE);
        }
    }

    private void check(boolean valid, String path, String reason) {
        if (!valid) {
            throw new IllegalArgumentException("Tool '" + toolId + "' " + path + ": " + reason);
        }
    }
}
