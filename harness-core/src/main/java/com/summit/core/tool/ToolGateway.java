package com.summit.core.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.mcp.McpToolScope;

import java.util.Objects;

/**
 * The single model-facing entry through which every tool this run did not declare is called.
 *
 * <p><b>Why a gateway.</b> Declaring a tool only once the model has looked it up changes the tool
 * list in the middle of a run, and the tool list sits at the head of the prompt: every lookup
 * invalidated the provider's prefix cache and the signatures bound to it. With the gateway the tool
 * list is the static tools plus this one entry for the whole run; a tool's schema reaches the model
 * only as the result of a lookup, behind the cached prefix.</p>
 *
 * <p><b>Two sources, one entry.</b> A remote (MCP) tool of this request's {@link McpToolScope} and a
 * local tool the request discloses on demand (its {@code deferredTools} list) are both reached
 * here — the model sees one name and one argument shape for either. A tool the request declares
 * stays a direct call: the gateway is for what the model was given no definition for, and refusing a
 * declared built-in here is what keeps the gateway from becoming a way around the static whitelist.</p>
 *
 * <p><b>Boundary normalization, not an executor.</b> A gateway call is rewritten at the execution
 * entry into the call of the tool it names — same call id, same request index, the inner arguments
 * as the argument string — and from there takes exactly the path a direct call takes: resolution,
 * admission, concurrency, timeout, output truncation and tool-call events all see the real tool.
 * The model's own transcript keeps the gateway call; runtime events, audit and results carry the
 * real tool name. Anything that counts tools "as the model reported them" will therefore disagree
 * with the runtime events by design.</p>
 *
 * <p>The gateway itself is an ordinary registered definition — a run that wants tools it did not
 * declare names {@link #NAME} in its whitelist like any other tool, and being a framework kernel
 * tool it is declared to every run regardless.</p>
 */
public final class ToolGateway {

    /** Model-facing name of the gateway. */
    public static final String NAME = KernelTools.CALL_TOOL;

    /**
     * Name of the lookup entry that hands the model a tool's schema. The gateway is the call half of
     * that lookup: a run sees both, and neither implies the other.
     */
    public static final String DISCOVERY_TOOL = KernelTools.SEARCH;

    /** Field of the gateway arguments naming the tool to call. */
    public static final String TOOL_NAME_FIELD = "name";

    /** Field of the gateway arguments carrying the named tool's own arguments. */
    public static final String ARGUMENTS_FIELD = "arguments";

    private static final ObjectMapper JSON = new ObjectMapper();

    private ToolGateway() {
    }

    /** Outcome of resolving one gateway call's arguments. */
    public sealed interface Resolution permits Target, Rejected {
    }

    /** The tool a gateway call stands for, with the argument string its executor parses. */
    public record Target(String name, String arguments) implements Resolution {
    }

    /** Why a gateway call names no callable tool; written for the model to correct itself. */
    public record Rejected(String reason) implements Resolution {
    }

    public static boolean isGateway(String toolName) {
        return NAME.equals(toolName);
    }

    /**
     * The call a gateway call stands for, or the call itself when it is not a gateway call or names
     * nothing callable — the latter then resolves to the gateway definition, whose executor reports
     * the reason.
     */
    public static ToolCallRequest unwrap(ToolCallRequest call, McpToolScope scope, ToolRegistry registry) {
        return unwrap(call, scope, registry, null);
    }

    /**
     * Unwraps a gateway call under this round's {@link ToolSpec}: a forbidden, undeclared built-in or
     * kernel tool is left wrapped so the gateway definition itself reports why, instead of being
     * forwarded to a tool this run may not execute.
     */
    public static ToolCallRequest unwrap(ToolCallRequest call, McpToolScope scope, ToolRegistry registry, ToolSpec toolSpec) {
        if (call == null || !isGateway(call.name())) {
            return call;
        }
        return resolve(call.arguments(), scope, registry, toolSpec) instanceof Target target
                ? call.toBuilder().name(target.name()).arguments(target.arguments()).build()
                : call;
    }

    /**
     * Resolves the arguments of a gateway call against the request's scope and the static registry:
     * a remote tool of the scope and an on-demand tool of the registry are both callable here.
     *
     * @param argumentsJson the gateway call's arguments, {@code {"name": ..., "arguments": ...}}
     * @param scope         the MCP tools of the request, may be null
     * @param registry      the static tools of the process, may be null
     */
    public static Resolution resolve(String argumentsJson, McpToolScope scope, ToolRegistry registry) {
        return resolve(argumentsJson, scope, registry, null);
    }

    /**
     * Resolves the arguments of a gateway call under this round's {@link ToolSpec}.
     *
     * <p>A name resolves in one order, so the model is never told two different things about one
     * call: a forbidden name is refused first (on both paths), then a registered tool by whether this
     * round may run it at all and whether it was declared — declared means "call it directly", only
     * disclosed on demand means the gateway is the way in — and finally a remote tool of the request's
     * scope. Refusals that a retry cannot fix say so, since a "call it directly" hint on a tool this
     * run cannot run is what made the model retry in the first place.
     */
    public static Resolution resolve(String argumentsJson, McpToolScope scope, ToolRegistry registry, ToolSpec toolSpec) {
        McpToolScope tools = scope == null ? McpToolScope.EMPTY : scope;

        JsonNode envelope = readObject(argumentsJson);
        if (envelope == null) {
            return new Rejected(NAME + " expects a JSON object {\"" + TOOL_NAME_FIELD + "\": <tool name>, \""
                    + ARGUMENTS_FIELD + "\": {...}}");
        }
        JsonNode nameNode = envelope.get(TOOL_NAME_FIELD);
        String name = nameNode == null || !nameNode.isTextual() ? "" : nameNode.asText().strip();
        if (name.isEmpty()) {
            return new Rejected(NAME + " requires \"" + TOOL_NAME_FIELD
                    + "\": the exact tool name returned by " + DISCOVERY_TOOL);
        }
        if (isGateway(name)) {
            return new Rejected(NAME + " cannot call itself. Do not retry calling it.");
        }
        if (toolSpec != null && toolSpec.forbids(name)) {
            return new Rejected("Tool '" + name + "' is forbidden in this run and cannot be called directly or through "
                    + NAME + ". Do not retry calling it.");
        }

        ToolDefinition<?> builtIn = registry == null ? null : registry.getTool(name);
        if (builtIn != null) {
            return builtInResolution(name, builtIn, envelope, toolSpec);
        }
        if (KernelTools.isKernel(name)) {
            return new Rejected("'" + name + "' is a framework kernel tool and cannot be called through "
                    + NAME + ". Do not retry.");
        }
        ToolDefinition<?> remote = tools.getTool(name);
        if (remote == null) {
            return new Rejected("unknown tool '" + name + "': use " + DISCOVERY_TOOL
                    + " to find the exact name of a tool that is callable in this run");
        }
        return target(name, remote, envelope);
    }

    /**
     * A registered tool is callable through the gateway only when this round discloses it on demand:
     * a declared tool must be called directly, and a tool outside both lists — or a request with no
     * spec at all, which declares nothing but the kernel tools — is not this run's to call.
     */
    private static Resolution builtInResolution(String name, ToolDefinition<?> builtIn, JsonNode envelope,
                                                ToolSpec toolSpec) {
        if (toolSpec == null || !builtIn.executableUnder(toolSpec)) {
            return new Rejected("Tool '" + name + "' is not available in this run "
                    + "(forbidden or outside the allowed tool set) and cannot be called directly or through "
                    + NAME + ". Do not retry calling it.");
        }
        return builtIn.visibleToModel(toolSpec.getToolList())
                ? new Rejected("'" + name + "' is a built-in tool declared in this run: call it directly, not through "
                        + NAME)
                : target(name, builtIn, envelope);
    }

    /** The resolved target, or the refusal that repeats the tool's schema so a stale lookup can recover. */
    private static Resolution target(String name, ToolDefinition<?> tool, JsonNode envelope) {
        String arguments = argumentsOf(envelope.get(ARGUMENTS_FIELD));
        if (arguments == null) {
            return new Rejected("\"" + ARGUMENTS_FIELD + "\" of " + NAME + " must be a JSON object matching the"
                    + " parameter schema of '" + name + "': "
                    + Objects.requireNonNullElse(tool.parametersJsonSchema(), "{}"));
        }
        return new Target(name, arguments);
    }

    /**
     * The named tool's arguments as the string its executor parses. A missing value means no
     * arguments; a string holding a JSON object — models double-encode now and then — is accepted
     * as that object. Anything else is not an argument object.
     */
    private static String argumentsOf(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "{}";
        }
        if (node.isTextual()) {
            String text = node.asText();
            if (text.isBlank()) {
                return "{}";
            }
            JsonNode parsed = readObject(text);
            return parsed == null ? null : write(parsed);
        }
        return node.isObject() ? write(node) : null;
    }

    private static JsonNode readObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(text);
            return node != null && node.isObject() ? node : null;
        } catch (JsonProcessingException malformed) {
            return null;
        }
    }

    private static String write(JsonNode node) {
        try {
            return JSON.writeValueAsString(node);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("A parsed JSON tree must serialize", impossible);
        }
    }
}
