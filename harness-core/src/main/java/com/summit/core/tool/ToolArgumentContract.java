package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One argument contract declared by a tool's parameter schema.
 *
 * <p>A schema constraint is only ever shown to the model: nothing on the model's side enforces it,
 * and a model that ignores it produces a call that looks valid. Paying the declaration out is
 * therefore the execution layer's job, which is what this record describes. Enforced: presence and
 * non-blankness of a required argument, {@code enum}/{@code const} membership, and a collection's
 * {@code minItems}/{@code maxItems}/{@code uniqueItems}. Constraints a schema can also state —
 * patterns, formats, numeric bounds, nested item schemas — deliberately stay the executor's
 * business: promising them here would mean shipping half a JSON Schema validator.</p>
 */
public record ToolArgumentContract(
        String name,
        boolean required,
        List<String> allowedValues,
        CollectionBounds collection
) {

    public ToolArgumentContract {
        allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
    }

    /**
     * Bounds a collection argument declares. {@code -1} means the schema set no bound, so only
     * declared bounds are enforced and an absent {@code maxItems} never reads as a bound of its own.
     */
    public record CollectionBounds(int minItems, int maxItems, boolean uniqueItems) {

        /** The bounds this property declares, or {@code null} when it declares none. */
        private static CollectionBounds declaredBy(JsonNode property) {
            int minItems = property.path("minItems").asInt(-1);
            int maxItems = property.path("maxItems").asInt(-1);
            boolean uniqueItems = property.path("uniqueItems").asBoolean(false);
            return minItems < 0 && maxItems < 0 && !uniqueItems
                    ? null
                    : new CollectionBounds(minItems, maxItems, uniqueItems);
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
                    allowedValuesOf(property.getValue()),
                    CollectionBounds.declaredBy(property.getValue())));
        }
        // A required name without a property declaration is still a promise the call must keep;
        // appending it after the declared properties keeps the reported order stable.
        for (String name : requiredNames) {
            if (!declared.contains(name)) {
                contracts.add(new ToolArgumentContract(name, true, List.of(), null));
            }
        }
        return contracts;
    }

    /**
     * What this call broke against the contract, phrased so the model can correct it. Empty when the
     * value complies, including when an optional argument is absent.
     */
    public List<String> violationsIn(JsonNode arguments) {
        JsonNode value = arguments.get(name);
        if (value == null || value.isNull() || (value.isValueNode() && value.asText().isBlank())) {
            return required ? List.of(name + " is required and must not be empty") : List.of();
        }
        List<String> violations = new ArrayList<>();
        if (!allowedValues.isEmpty() && !allowedValues.contains(value.asText())) {
            violations.add(name + " must be one of " + allowedValues + " but was " + value.asText());
        }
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
        }
        return violations;
    }

    /** {@code enum} values, or the single {@code const} value, as the text a call carries. */
    private static List<String> allowedValuesOf(JsonNode property) {
        Set<String> values = new LinkedHashSet<>();
        JsonNode declared = property.path("enum");
        if (declared.isArray()) {
            declared.forEach(value -> values.add(value.asText()));
        }
        JsonNode constant = property.path("const");
        if (!constant.isMissingNode() && !constant.isNull()) {
            values.add(constant.asText());
        }
        return List.copyOf(values);
    }

    private static Set<String> textValues(JsonNode array) {
        Set<String> values = new LinkedHashSet<>();
        if (array.isArray()) {
            array.forEach(value -> values.add(value.asText()));
        }
        return values;
    }

    private static boolean hasRepeatedItems(JsonNode array) {
        Set<JsonNode> seen = new HashSet<>();
        for (JsonNode item : array) {
            if (!seen.add(item)) {
                return true;
            }
        }
        return false;
    }
}
