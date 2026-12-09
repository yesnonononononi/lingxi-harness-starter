package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * One argument contract declared by a tool's parameter schema.
 *
 * <p>A schema constraint is only ever shown to the model: nothing on the model's side enforces it,
 * and a model that ignores it produces a call that looks valid. Paying the declaration out is
 * therefore the execution layer's job, which is what this record describes. Every keyword the
 * structured annotation surface can state is listed in {@link #ENFORCED_KEYWORDS} and answered
 * here: the annotation DSL declares nothing this class does not check. A schema supplied as raw
 * JSON may still carry keywords outside that set — those are the executor's business, and
 * promising them here would mean shipping half a JSON Schema validator.</p>
 */
public record ToolArgumentContract(
        String name,
        boolean required,
        String type,
        AllowedValues allowedValues,
        Bounds bounds
) {

    /**
     * The JSON Schema keywords whose declaration the framework pays out. Anything the structured
     * annotation surface can emit must appear here — {@code ToolParameterSchemaBuilder} is gated by
     * a test that fails as soon as it emits a keyword this set does not name.
     *
     * <p>{@code type} covers a property's own type, and {@code items.type} the type of every element
     * of an array: the same keyword read one level down, and both checked here.</p>
     */
    public static final Set<String> ENFORCED_KEYWORDS = Set.of(
            "type", "required", "additionalProperties",
            "enum", "const",
            "minLength", "maxLength",
            "minimum", "maximum",
            "items.type", "minItems", "maxItems", "uniqueItems");

    public ToolArgumentContract {
        allowedValues = allowedValues == null ? AllowedValues.NONE : allowedValues;
    }

    /**
     * Value constraints declared by {@code enum} and/or {@code const}. Kept separate so declaring
     * both enforces their intersection rather than widening {@code const} to the enum list.
     */
    public record AllowedValues(List<JsonNode> enumValues, JsonNode constant) {
        public static final AllowedValues NONE = new AllowedValues(List.of(), null);

        public AllowedValues {
            enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        }

        private static AllowedValues declaredBy(JsonNode property) {
            List<JsonNode> enumValues = new ArrayList<>();
            JsonNode declared = property.path("enum");
            if (declared.isArray()) {
                declared.forEach(value -> {
                    if (enumValues.stream().noneMatch(existing -> sameValue(existing, value))) {
                        enumValues.add(value);
                    }
                });
            }
            JsonNode constantNode = property.path("const");
            JsonNode constant = !constantNode.isMissingNode() && !constantNode.isNull() ? constantNode : null;
            return enumValues.isEmpty() && constant == null
                    ? NONE
                    : new AllowedValues(enumValues, constant);
        }
    }

    /**
     * What one argument may contain. Every field reads as "not declared" when it is
     * {@code -1}, {@code null} or an absent nested record, so an undeclared bound is never enforced
     * as a bound of its own.
     */
    public record Bounds(
            int minLength,
            int maxLength,
            BigDecimal minimum,
            BigDecimal maximum,
            CollectionBounds collection
    ) {

        /** What this property declares, or {@code null} when it declares no bound at all. */
        private static Bounds declaredBy(JsonNode property) {
            int minLength = property.path("minLength").asInt(-1);
            int maxLength = property.path("maxLength").asInt(-1);
            BigDecimal minimum = decimalOrNull(property.path("minimum"));
            BigDecimal maximum = decimalOrNull(property.path("maximum"));
            CollectionBounds collection = CollectionBounds.declaredBy(property);
            return minLength < 0 && maxLength < 0 && minimum == null && maximum == null && collection == null
                    ? null
                    : new Bounds(minLength, maxLength, minimum, maximum, collection);
        }
    }

    /**
     * Bounds an array argument declares. {@code -1} means the schema set no bound, {@code null}
     * item type means the schema names none, so only declared bounds are enforced.
     */
    public record CollectionBounds(String itemType, int minItems, int maxItems, boolean uniqueItems) {

        /** The bounds this property declares, or {@code null} when it declares none. */
        private static CollectionBounds declaredBy(JsonNode property) {
            String itemType = textualOrNull(property.path("items").path("type"));
            int minItems = property.path("minItems").asInt(-1);
            int maxItems = property.path("maxItems").asInt(-1);
            boolean uniqueItems = property.path("uniqueItems").asBoolean(false);
            return itemType == null && minItems < 0 && maxItems < 0 && !uniqueItems
                    ? null
                    : new CollectionBounds(itemType, minItems, maxItems, uniqueItems);
        }
    }

    /**
     * The contracts a schema declares, in declaration order. Read back from the emitted schema so
     * every declaration path — structured parameters, a raw schema string, a remote MCP schema —
     * yields the same contracts, and so the enforced rules are exactly what the model was shown.
     */
    public static List<ToolArgumentContract> listFrom(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return List.of();
        }
        Set<String> requiredNames = textValues(schema.path("required"));
        List<ToolArgumentContract> contracts = new ArrayList<>();
        Set<String> declared = new HashSet<>();
        for (Map.Entry<String, JsonNode> property : schema.path("properties").properties()) {
            declared.add(property.getKey());
            contracts.add(new ToolArgumentContract(
                    property.getKey(),
                    requiredNames.contains(property.getKey()),
                    textualOrNull(property.getValue().path("type")),
                    AllowedValues.declaredBy(property.getValue()),
                    Bounds.declaredBy(property.getValue())));
        }
        // A required name without a property declaration is still a promise the call must keep;
        // appending it after the declared properties keeps the reported order stable.
        for (String name : requiredNames) {
            if (!declared.contains(name)) {
                contracts.add(new ToolArgumentContract(name, true, null, AllowedValues.NONE, null));
            }
        }
        return contracts;
    }

    /**
     * What this call broke against the contract, phrased so the model can correct it. Empty when the
     * value complies, including when an optional argument is absent.
     *
     * <p>{@code required} judges presence only: the key must be there and must not be {@code null}.
     * An explicitly empty string satisfies it, because that is what the keyword has always meant in
     * JSON Schema and some arguments carry it as a real value — a tool that writes a new file may
     * legitimately be asked to write no content at all. Emptiness is a separate promise: a tool that
     * refuses a blank value declares {@code minLength}, and that bound is what reports it.</p>
     */
    public List<String> violationsIn(JsonNode arguments) {
        JsonNode value = arguments.get(name);
        if (value == null || value.isNull()) {
            return required ? List.of(name + " is required") : List.of();
        }
        if (type != null && !matchesType(value, type)) {
            // One decisive message: a value of the wrong shape also breaks every enum, length and
            // collection rule below, and listing those would bury the single thing to fix.
            return List.of(name + " must be of type " + type);
        }
        List<String> violations = new ArrayList<>();
        if (!allowedValues.enumValues().isEmpty()
                && allowedValues.enumValues().stream().noneMatch(allowed -> sameValue(allowed, value))) {
            violations.add(name + " must be one of " + renderList(allowedValues.enumValues()) + " but was " + render(value));
        }
        if (allowedValues.constant() != null && !sameValue(allowedValues.constant(), value)) {
            violations.add(name + " must be " + render(allowedValues.constant()) + " but was " + render(value));
        }
        if (bounds != null) {
            addBoundViolations(violations, value);
        }
        return violations;
    }

    private void addBoundViolations(List<String> violations, JsonNode value) {
        if (value.isTextual() && (bounds.minLength() >= 0 || bounds.maxLength() >= 0)) {
            String text = value.asText();
            // Code points, not chars: a surrogate pair is one character to the model and to the spec.
            int length = text.codePointCount(0, text.length());
            if (bounds.minLength() >= 0 && length < bounds.minLength()) {
                violations.add(name + " must be at least " + bounds.minLength() + " character(s) long");
            }
            if (bounds.maxLength() >= 0 && length > bounds.maxLength()) {
                violations.add(name + " must be at most " + bounds.maxLength() + " character(s) long");
            }
        }
        if (value.isNumber()) {
            BigDecimal number = value.decimalValue();
            if (bounds.minimum() != null && number.compareTo(bounds.minimum()) < 0) {
                violations.add(name + " must be at least " + bounds.minimum().toPlainString());
            }
            if (bounds.maximum() != null && number.compareTo(bounds.maximum()) > 0) {
                violations.add(name + " must be at most " + bounds.maximum().toPlainString());
            }
        }
        CollectionBounds collection = bounds.collection();
        if (collection != null && value.isArray()) {
            if (collection.minItems() >= 0 && value.size() < collection.minItems()) {
                violations.add(name + " must contain at least " + collection.minItems() + " item(s)");
            }
            if (collection.maxItems() >= 0 && value.size() > collection.maxItems()) {
                violations.add(name + " must contain at most " + collection.maxItems() + " item(s)");
            }
            if (collection.uniqueItems() && hasRepeatedItems(value)) {
                violations.add(name + " must not repeat items");
            }
            if (collection.itemType() != null) {
                for (int index = 0; index < value.size(); index++) {
                    JsonNode item = value.get(index);
                    if (!matchesType(item, collection.itemType())) {
                        violations.add(name + "[" + index + "] must be of type " + collection.itemType());
                    }
                }
            }
        }
    }

    /**
     * Whether the value carries the declared JSON Schema type. An {@code integer} is decided by
     * mathematical value, so {@code 1.0} passes and {@code 1.5} does not; a type this method does
     * not recognize (a union, a blank string) is left to the executor rather than guessed at.
     */
    private static boolean matchesType(JsonNode value, String type) {
        return switch (type) {
            case "string" -> value.isTextual();
            case "integer" -> value.isNumber() && value.decimalValue().stripTrailingZeros().scale() <= 0;
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> true;
        };
    }

    /**
     * Equality as JSON values, not as text: {@code "1"} never passes an {@code enum: [1]}, and
     * {@code 1.0} passes an {@code enum: [1]} because the numbers are the same number.
     */
    private static boolean sameValue(JsonNode allowed, JsonNode value) {
        if (allowed.isNumber() && value.isNumber()) {
            return allowed.decimalValue().stripTrailingZeros()
                    .compareTo(value.decimalValue().stripTrailingZeros()) == 0;
        }
        return allowed.equals(value);
    }

    private static String renderList(List<JsonNode> values) {
        return values.stream().map(ToolArgumentContract::render).toList().toString();
    }

    /** The value as the model wrote it: bare text stays bare, everything else keeps its JSON form. */
    private static String render(JsonNode value) {
        return value.isTextual() ? value.asText() : value.toString();
    }

    private static BigDecimal decimalOrNull(JsonNode number) {
        return number.isNumber() ? number.decimalValue() : null;
    }

    private static String textualOrNull(JsonNode text) {
        return text.isTextual() && !text.asText().isBlank() ? text.asText() : null;
    }

    private static Set<String> textValues(JsonNode array) {
        Set<String> values = new LinkedHashSet<>();
        if (array.isArray()) {
            array.forEach(value -> values.add(value.asText()));
        }
        return values;
    }

    private static boolean hasRepeatedItems(JsonNode array) {
        Set<Object> seen = new HashSet<>();
        for (JsonNode item : array) {
            if (!seen.add(normalizedItem(item))) {
                return true;
            }
        }
        return false;
    }

    private static Object normalizedItem(JsonNode item) {
        if (item.isNumber()) {
            BigDecimal value = item.decimalValue();
            return value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
        }
        return item;
    }
}
