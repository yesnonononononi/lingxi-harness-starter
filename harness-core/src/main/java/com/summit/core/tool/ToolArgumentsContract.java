package com.summit.core.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.summit.core.json.LenientJsonReader;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a tool's parameter schema promises about the call as a whole, as opposed to about one
 * argument.
 *
 * <p>One root-level keyword is enforced here and nowhere else: {@code additionalProperties: false}
 * means the call must not carry a name the schema never declared. It was shown to the model long
 * before this record existed and was never paid out, so a call full of invented keys reached the
 * executor and was silently ignored there.</p>
 *
 * <p>The object shape itself is demanded where the schema depends on it — a required argument or a
 * closed root. A tool that requires nothing may be called with text its own executor parses, which
 * is why a class of kernel tools passes bare arguments legitimately. Only the top level is judged:
 * a nested object's own {@code additionalProperties} stays the executor's business, exactly like
 * every keyword outside {@link ToolArgumentContract#ENFORCED_KEYWORDS}.</p>
 */
public record ToolArgumentsContract(
        boolean additionalPropertiesAllowed,
        List<String> declaredNames,
        List<ToolArgumentContract> properties
) {

    /** A contract for a schema that promises nothing: no closed keys, no arguments. */
    public static final ToolArgumentsContract NONE = new ToolArgumentsContract(true, List.of(), List.of());

    public ToolArgumentsContract {
        declaredNames = declaredNames == null ? List.of() : List.copyOf(declaredNames);
        properties = properties == null ? List.of() : List.copyOf(properties);
    }

    /**
     * The root contract a schema declares. Read back from the emitted schema so structured
     * parameters, a raw schema string and a remote MCP {@code inputSchema} answer identically.
     */
    public static ToolArgumentsContract from(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            return NONE;
        }
        JsonNode additionalProperties = schema.path("additionalProperties");
        List<String> declaredNames = new ArrayList<>();
        for (Map.Entry<String, JsonNode> property : schema.path("properties").properties()) {
            declaredNames.add(property.getKey());
        }
        return new ToolArgumentsContract(
                !additionalProperties.isBoolean() || additionalProperties.booleanValue(),
                declaredNames,
                ToolArgumentContract.listFrom(schema));
    }

    /**
     * What this call broke against the root contract and its per-argument contracts, phrased so the
     * model can correct it. Empty when the call complies.
     *
     * <p>Blank arguments read as an empty object: the model sending nothing means it sent no
     * arguments, and a tool that requires none is legitimately called that way.</p>
     */
    public List<String> violationsIn(String args) {
        JsonNode arguments = args == null || args.isBlank()
                ? LenientJsonReader.readTree("{}")
                : LenientJsonReader.readFirstObject(args);
        if (arguments == null || !arguments.isObject()) {
            return demandsObject()
                    ? List.of("arguments must be a JSON object")
                    : List.of();
        }
        List<String> violations = new ArrayList<>(undeclaredNamesIn(arguments));
        for (ToolArgumentContract property : properties) {
            violations.addAll(property.violationsIn(arguments));
        }
        return violations;
    }

    /** Whether this schema gives its executor a reason to need an object rather than bare text. */
    private boolean demandsObject() {
        return !additionalPropertiesAllowed
                || properties.stream().anyMatch(ToolArgumentContract::required);
    }

    /**
     * Names the call carries that the schema never declared, reported only when the root closed
     * the object. Without that keyword an extra name is not a broken promise, so it is not a
     * violation — the executor decides what to do with it.
     */
    private List<String> undeclaredNamesIn(JsonNode arguments) {
        if (additionalPropertiesAllowed) {
            return List.of();
        }
        Set<String> undeclared = new LinkedHashSet<>();
        arguments.fieldNames().forEachRemaining(name -> {
            if (!declaredNames.contains(name)) {
                undeclared.add(name);
            }
        });
        return undeclared.isEmpty()
                ? List.of()
                : List.of("arguments must not carry undeclared names " + undeclared
                        + "; this tool declares " + declaredNames);
    }
}
