package com.summit.kernel.tools.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.ToolSpec;
import com.summit.core.mcp.McpSession;
import com.summit.core.tool.ToolGateway;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The gateway definition and the reason it hands back.
 *
 * <p>A resolvable call never reaches this executor — the execution entry rewrites it into the remote
 * tool's own call. What is left is the refusal path, and it is the model's only feedback: the reason
 * must name the way out (the lookup entry), the schema of a mistyped argument object, and the fact
 * that a built-in is not reachable through the gateway.</p>
 */
class CallToolExecutorTest {

    private static final String REMOTE = "mcp_github_get_me";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CallToolExecutor executor = new CallToolExecutor(() -> registry());

    @Test
    void anUnknownNameIsAnsweredWithTheWayToFindTheRealOne() {
        ToolExecuteResult result = executor.execute(execution(
                "{\"name\":\"mcp_absent\",\"arguments\":{}}", McpToolScope.EMPTY));

        assertFalse(result.isSuccess());
        assertTrue(result.getToolOutput().contains("unknown tool 'mcp_absent'"), result.getToolOutput());
        assertTrue(result.getToolOutput().contains(ToolGateway.DISCOVERY_TOOL), result.getToolOutput());
    }

    @Test
    void aBuiltInToolIsRefusedInsteadOfForwarded() {
        // No spec at all declares nothing but the kernel tools, so the built-in is out of reach.
        ToolExecuteResult outside = executor.execute(execution(
                "{\"name\":\"read_file\",\"arguments\":{}}", McpToolScope.EMPTY));

        assertFalse(outside.isSuccess());
        assertTrue(outside.getToolOutput().contains("is not available in this run"), outside.getToolOutput());

        // Declared this round: it is the model's own tool and must be called directly.
        ToolSpec declaring = ToolSpec.builder().toolList(List.of("read_file")).build();
        ToolExecuteResult declared = executor.execute(execution(
                "{\"name\":\"read_file\",\"arguments\":{}}", McpToolScope.EMPTY, declaring));

        assertTrue(declared.getToolOutput().contains("is a built-in tool"), declared.getToolOutput());
        assertTrue(declared.getToolOutput().contains("call it directly"), declared.getToolOutput());
    }

    @Test
    void aDeferredBuiltInToolIsResolvableThroughTheGateway() {
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("other_tool"))
                .deferredTools(List.of("read_file"))
                .build();
        ToolExecuteResult result = executor.execute(execution(
                "{\"name\":\"read_file\",\"arguments\":{}}", McpToolScope.EMPTY, spec));

        // The runtime rewrites this call before it reaches the executor; reaching here means the
        // rewrite was bypassed, and the executor must say so instead of calling the tool itself.
        assertFalse(result.isSuccess());
        assertTrue(result.getToolOutput().contains("on its own"), result.getToolOutput());
    }

    @Test
    void aForbiddenOrUnlistedBuiltInToolFailsFastWithDoNotRetry() {
        ToolSpec readOnlySpec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .forbiddenTools(List.of("read_file"))
                .build();
        ToolExecution execution = ToolExecution.builder()
                .id("call-2")
                .executionId("execution-1")
                .args("{\"name\":\"read_file\",\"arguments\":{}}")
                .accessScope(new ToolAccessScope(readOnlySpec, McpToolScope.EMPTY, null))
                .build();

        ToolExecuteResult result = executor.execute(execution);

        assertFalse(result.isSuccess());
        assertEquals(ToolCallStatus.REJECTED, result.getStatus());
        assertTrue(result.getToolOutput().contains("Do not retry"), result.getToolOutput());
        assertFalse(result.getToolOutput().contains("call it directly"), result.getToolOutput());
    }

    @Test
    void aMistypedArgumentsObjectIsAnsweredWithTheTargetSchema() {
        ToolExecuteResult result = executor.execute(execution(
                "{\"name\":\"" + REMOTE + "\",\"arguments\":\"oops\"}", scopeOf(remote(REMOTE))));

        assertFalse(result.isSuccess());
        assertTrue(result.getToolOutput().contains("{\"type\":\"object\"}"), result.getToolOutput());
    }

    @Test
    void aResolvableEnvelopeIsNotCalledFromHere() {
        // Only the runtime forwards a resolved call; reaching this branch means someone bypassed it,
        // and silently calling the remote tool twice would be far worse than saying so.
        ToolExecuteResult result = executor.execute(execution(
                "{\"name\":\"" + REMOTE + "\",\"arguments\":{}}", scopeOf(remote(REMOTE))));

        assertFalse(result.isSuccess());
        assertTrue(result.getToolOutput().contains("on its own"), result.getToolOutput());
        assertTrue(result.getToolOutput().contains(REMOTE), result.getToolOutput());
    }

    @Test
    void withoutARegistryEveryRemoteNameIsStillRefusedRatherThanCrashing() {
        CallToolExecutor registryless = new CallToolExecutor(() -> null);

        ToolExecuteResult result = registryless.execute(execution(
                "{\"name\":\"" + REMOTE + "\",\"arguments\":{}}", scopeOf(remote(REMOTE))));

        assertFalse(result.isSuccess());
        assertTrue(result.getToolOutput().contains("on its own"), result.getToolOutput());
    }

    @Test
    void theRegisteredDefinitionCarriesAStaticSchemaAndASerialPolicy() throws Exception {
        ToolDefinition<CallToolExecutor> definition = new CallToolAutoConfiguration()
                .callToolDefinition(provider(registry()));

        assertEquals(CallToolExecutor.NAME, definition.name());
        assertEquals(ToolGateway.NAME, definition.name());
        assertEquals(ConcurrentPolicy.SERIAL, definition.concurrentPolicy(),
                "a remote tool's side effects are unknown, so a gateway call never runs concurrently");
        assertTrue(definition.hasSideEffects());

        // The declaration sits at the head of the prompt: nothing about the run may leak into it.
        JsonNode schema = objectMapper.readTree(definition.parametersJsonSchema());
        assertEquals("object", schema.get("type").asText());
        assertEquals("name", schema.get("required").get(0).asText());
        assertTrue(schema.get("properties").has(ToolGateway.TOOL_NAME_FIELD));
        assertTrue(schema.get("properties").has(ToolGateway.ARGUMENTS_FIELD));
        // Nothing about the run may leak in: a per-run description would move the prompt's head.
        assertTrue(definition.description().contains(ToolGateway.DISCOVERY_TOOL),
                "the description must point at the lookup entry");
    }

    // --- fixtures --------------------------------------------------------------------------

    private static ToolExecution execution(String args, McpToolScope scope) {
        return ToolExecution.builder()
                .id("call-1")
                .executionId("execution-1")
                .args(args)
                .accessScope(new ToolAccessScope(null, scope, null))
                .build();
    }

    private static ToolExecution execution(String args, McpToolScope scope, ToolSpec toolSpec) {
        return ToolExecution.builder()
                .id("call-1")
                .executionId("execution-1")
                .args(args)
                .accessScope(new ToolAccessScope(toolSpec, scope, null))
                .build();
    }

    private static ToolRegistry registry() {
        return new ToolRegistry(List.of(ToolDefinition.builder()
                .id("read_file").name("read_file").maxOutput(100).timeout(5L)
                .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
                .hasSideEffects(false)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build()));
    }

    private static ToolDefinition<?> remote(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).maxOutput(100).timeout(5L)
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

    private static ObjectProvider<ToolRegistry> provider(ToolRegistry registry) {
        return new ObjectProvider<>() {
            @Override
            public ToolRegistry getObject() {
                return registry;
            }

            @Override
            public ToolRegistry getObject(Object... args) {
                return registry;
            }

            @Override
            public ToolRegistry getIfAvailable() {
                return registry;
            }

            @Override
            public ToolRegistry getIfUnique() {
                return registry;
            }
        };
    }
}
