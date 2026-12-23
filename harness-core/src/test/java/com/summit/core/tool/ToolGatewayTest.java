package com.summit.core.tool;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.mcp.McpSession;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The gateway's argument contract and its two refusals.
 *
 * <p>Rewriting is the whole mechanism: {@link ToolGateway#unwrap} turns one call into the call of
 * the remote tool it names, keeping the caller's identity, and answers the call unchanged whenever it
 * names nothing callable — the gateway definition then reports the reason. Both halves have to hold,
 * or a name the model made up would either be forwarded to a tool that does not exist or be lost.</p>
 */
class ToolGatewayTest {

    private static final String REMOTE = "mcp_github_get_me";

    @Test
    void aGatewayCallBecomesTheCallOfTheRemoteToolItNames() {
        ToolCallRequest call = call("{\"name\":\"" + REMOTE + "\",\"arguments\":{\"q\":\"hello\"}}");

        ToolCallRequest unwrapped = ToolGateway.unwrap(call, scopeOf(remote(REMOTE)), registry());

        assertEquals(REMOTE, unwrapped.name());
        assertEquals("{\"q\":\"hello\"}", unwrapped.arguments());
        assertEquals(call.id(), unwrapped.id(), "the call identity is what ties the events together");
        assertEquals(call.requestIndex(), unwrapped.requestIndex());
    }

    @Test
    void aCallOfAnyOtherToolIsReturnedUntouched() {
        ToolCallRequest call = new ToolCallRequest("call-1", "read_file", 2, "{\"path\":\"a.txt\"}");

        assertSame(call, ToolGateway.unwrap(call, scopeOf(remote(REMOTE)), registry()));
        assertNull(ToolGateway.unwrap(null, scopeOf(remote(REMOTE)), registry()));
    }

    @Test
    void aMissingArgumentsFieldBecomesAnEmptyObject() {
        ToolCallRequest unwrapped = ToolGateway.unwrap(
                call("{\"name\":\"" + REMOTE + "\"}"), scopeOf(remote(REMOTE)), registry());

        assertEquals(REMOTE, unwrapped.name());
        assertEquals("{}", unwrapped.arguments(), "a tool without parameters must not be called with null");
    }

    @Test
    void aDoubleEncodedArgumentsStringIsAcceptedAsItsObject() {
        // Models stringify the nested object now and then; the remote tool still wants the object.
        ToolCallRequest unwrapped = ToolGateway.unwrap(
                call("{\"name\":\"" + REMOTE + "\",\"arguments\":\"{\\\"q\\\":\\\"hello\\\"}\"}"),
                scopeOf(remote(REMOTE)), registry());

        assertEquals(REMOTE, unwrapped.name());
        assertEquals("{\"q\":\"hello\"}", unwrapped.arguments());
    }

    @Test
    void aNameThatIsNotARemoteToolIsRefusedWithAReasonForTheModel() {
        assertRejected(call("{\"name\":\"mcp_absent\",\"arguments\":{}}"), "use search_tool");
        assertRejected(call("{\"arguments\":{}}"), "requires \"name\"");
        assertRejected(call("{\"name\":\"  \",\"arguments\":{}}"), "requires \"name\"");
        assertRejected(call("not json at all"), "expects a JSON object");
        assertRejected(call("[1,2]"), "expects a JSON object");
    }

    @Test
    void aBuiltInToolCannotBeReachedThroughTheGateway() {
        // Otherwise the gateway would be a way around the static whitelist.
        assertRejected(call("{\"name\":\"read_file\",\"arguments\":{}}"), "is not available in this run");

        ToolSpec declaring = ToolSpec.builder().toolList(List.of("read_file")).build();
        ToolGateway.Rejected declared = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"read_file\",\"arguments\":{}}",
                        McpToolScope.EMPTY, registry(), declaring));
        assertTrue(declared.reason().contains("call it directly"), declared.reason());
    }

    @Test
    void aDeferredToolIsReachedThroughTheGateway() {
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .deferredTools(List.of("write_wiki"))
                .build();
        ToolRegistry registry = new ToolRegistry(List.of(definition("read_file"), definition("write_wiki")));
        ToolCallRequest call = call("{\"name\":\"write_wiki\",\"arguments\":{\"name\":\"m1\",\"content\":\"x\"}}");

        ToolCallRequest unwrapped = ToolGateway.unwrap(call, McpToolScope.EMPTY, registry, spec);

        assertEquals("write_wiki", unwrapped.name());
        assertEquals("{\"name\":\"m1\",\"content\":\"x\"}", unwrapped.arguments());
        assertEquals(call.id(), unwrapped.id(), "the call identity is what ties the events together");
    }

    @Test
    void aForbiddenDeferredToolIsRefusedFast() {
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .deferredTools(List.of("write_wiki"))
                .forbiddenTools(List.of("write_wiki"))
                .build();
        ToolRegistry registry = new ToolRegistry(List.of(definition("write_wiki")));

        ToolGateway.Rejected rejected = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"write_wiki\",\"arguments\":{}}", McpToolScope.EMPTY, registry, spec));
        assertTrue(rejected.reason().contains("Do not retry"), rejected.reason());
    }

    @Test
    void aRegisteredToolOutsideBothListsIsNotReachable() {
        // Neither declared nor disclosed: the whitelist still governs what a run may call.
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();
        ToolRegistry registry = new ToolRegistry(List.of(definition("read_file"), definition("write_wiki")));

        ToolGateway.Rejected rejected = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"write_wiki\",\"arguments\":{}}", McpToolScope.EMPTY, registry, spec));
        assertTrue(rejected.reason().contains("Do not retry"), rejected.reason());
    }

    @Test
    void theGatewayCannotCallItself() {
        assertRejected(call("{\"name\":\"" + ToolGateway.NAME + "\",\"arguments\":{}}"), "cannot call itself");
    }

    @Test
    void aRefusedArgumentsValueCarriesTheTargetSchemaSoTheModelCanCorrectItself() {
        // The schema may have been pruned out of the conversation by then, so the refusal repeats it.
        String reason = ((ToolGateway.Rejected) ToolGateway.resolve(
                "{\"name\":\"" + REMOTE + "\",\"arguments\":5}", scopeOf(remote(REMOTE)), registry())).reason();

        assertTrue(reason.contains("\"arguments\""), reason);
        assertTrue(reason.contains("{\"type\":\"object\"}"), reason);
    }

    @Test
    void aRefusalIsNeverSilent() {
        // Every branch of the contract must produce a sentence, since it is the model's only hint.
        for (String arguments : List.of("", "{}", "{\"name\":\"absent\",\"arguments\":{}}",
                "{\"name\":\"" + ToolGateway.NAME + "\"}")) {
            assertInstanceOf(ToolGateway.Rejected.class,
                    ToolGateway.resolve(arguments, McpToolScope.EMPTY, registry()), arguments);
        }
    }

    @Test
    void theGatewayIsJustAnotherStaticName() {
        // No implicit coupling to the lookup entry: whitelisting search_tool does not expose the
        // gateway, and whitelisting the gateway does not expose the lookup.
        assertTrue(ToolGateway.isGateway(ToolGateway.NAME));
        assertFalse(ToolGateway.isGateway(ToolGateway.DISCOVERY_TOOL));
        assertFalse(ToolGateway.isGateway(null));
        assertFalse(ToolGateway.isGateway(" other "));
    }

    @Test
    void theGatewayNameStaysOutsideTheRemoteNamespace() {
        // Remote tools are published as mcp_ plus their own name: living in that namespace means a
        // server with a tool of that name would collide with the gateway.
        assertFalse(ToolGateway.NAME.startsWith("mcp_"), ToolGateway.NAME);
        assertTrue(ToolGateway.DISCOVERY_TOOL.startsWith("search"));
    }

    @Test
    void forbiddenToolsAreRejectedFastWithoutSuggestingDirectCall() {
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file", "write_wiki"))
                .forbiddenTools(List.of("write_wiki", REMOTE))
                .build();
        ToolRegistry reg = new ToolRegistry(List.of(definition("read_file"), definition("write_wiki")));

        ToolGateway.Rejected forbiddenBuiltIn = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"write_wiki\",\"arguments\":{}}",
                        scopeOf(remote(REMOTE)), reg, spec));
        assertTrue(forbiddenBuiltIn.reason().contains("Do not retry"), forbiddenBuiltIn.reason());
        assertFalse(forbiddenBuiltIn.reason().contains("call it directly"), forbiddenBuiltIn.reason());

        ToolGateway.Rejected forbiddenRemote = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"" + REMOTE + "\",\"arguments\":{}}",
                        scopeOf(remote(REMOTE)), reg, spec));
        assertTrue(forbiddenRemote.reason().contains("Do not retry"), forbiddenRemote.reason());

        ToolCallRequest remoteCall = call("{\"name\":\"" + REMOTE + "\",\"arguments\":{}}");
        assertSame(remoteCall, ToolGateway.unwrap(remoteCall, scopeOf(remote(REMOTE)), reg, spec));
    }

    @Test
    void builtInOutsideWhitelistIsRejectedFastWithoutSuggestingDirectCall() {
        ToolSpec spec = ToolSpec.builder().toolList(List.of("read_file")).build();
        ToolRegistry reg = new ToolRegistry(List.of(definition("read_file"), definition("write_wiki")));

        ToolGateway.Rejected outsideWhitelist = assertInstanceOf(ToolGateway.Rejected.class,
                ToolGateway.resolve("{\"name\":\"write_wiki\",\"arguments\":{}}",
                        McpToolScope.EMPTY, reg, spec));
        assertTrue(outsideWhitelist.reason().contains("Do not retry"), outsideWhitelist.reason());
        assertFalse(outsideWhitelist.reason().contains("call it directly"), outsideWhitelist.reason());
    }

    // --- fixtures --------------------------------------------------------------------------

    private static void assertRejected(ToolCallRequest call, String expectedFragment) {
        ToolGateway.Resolution resolution = ToolGateway.resolve(call.arguments(), scopeOf(remote(REMOTE)), registry());

        ToolGateway.Rejected rejected = assertInstanceOf(ToolGateway.Rejected.class, resolution);
        assertTrue(rejected.reason().contains(expectedFragment), rejected.reason());
        assertSame(call, ToolGateway.unwrap(call, scopeOf(remote(REMOTE)), registry()),
                "a refused call stays as it is, so the gateway definition answers it");
    }

    private static ToolCallRequest call(String arguments) {
        return new ToolCallRequest("call-1", ToolGateway.NAME, 3, arguments);
    }

    private static ToolRegistry registry() {
        return new ToolRegistry(List.of(definition("read_file")));
    }

    private static ToolDefinition<?> definition(String name) {
        AtomicBoolean called = new AtomicBoolean();
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(100).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .parametersJsonSchema("{\"type\":\"object\"}")
                .executor(execution -> {
                    called.set(true);
                    return ToolExecuteResult.success("ok");
                })
                .build();
    }

    private static ToolDefinition<?> remote(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(100).timeout(5_000L)
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .parametersJsonSchema("{\"type\":\"object\"}")
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
    }

    private static McpToolScope scopeOf(ToolDefinition<?>... tools) {
        List<ToolDefinition<? extends ToolExecutor>> scoped = List.of(tools);
        return McpToolScope.of(List.of(new McpSession() {
            @Override
            public String name() {
                return "test-server";
            }

            @Override
            public List<ToolDefinition<? extends ToolExecutor>> tools() {
                return scoped;
            }

            @Override
            public void close() {
            }
        }));
    }
}
