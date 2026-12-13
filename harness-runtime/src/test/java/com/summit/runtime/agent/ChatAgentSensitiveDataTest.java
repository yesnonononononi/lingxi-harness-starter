package com.summit.runtime.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.conf.McpConfig;
import com.summit.core.conf.McpTransport;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.json.ExecutionJson;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ModelCommand;
import com.summit.runtime.workspace.DefaultWorkspaceResolver;
import com.summit.runtime.workspace.LocalWorkspaceProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ChatAgentSensitiveDataTest {
    private static final SensitiveDataSpec MODEL = SensitiveDataSpec.builder().id(2113133924577333249L).version(7).build();
    private static final SensitiveDataSpec MCP = SensitiveDataSpec.builder().id(99L).version(3).build();

    @Test
    void restoredExecutionResolvesBothExactRevisionsWithoutPersistingResolvedSecrets() throws Exception {
        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        TextModelConfig model = TextModelConfig.builder().protocol(ModelProtocol.OPENAI).baseUrl("http://localhost/v1")
                .modelName("model").apiKey("model-secret-canary").build();
        McpConfig mcp = servers();
        assertTrue(mapper.writeValueAsString(model).contains("model-secret-canary"));
        assertTrue(mapper.writeValueAsString(mcp).contains("mcp-secret-canary"));
        List<String> references = new ArrayList<>();
        AtomicReference<ModelConfig> selectedModel = new AtomicReference<>();
        AtomicReference<McpConfig> selectedMcp = new AtomicReference<>();
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> {
                    references.add("model:" + id + ":" + version);
                    return model;
                })
                .mcpConfigSensitiveDataProvider((id, version) -> {
                    references.add("mcp:" + id + ":" + version);
                    return mcp;
                })
                .modelGateway(new ModelGateway() {
                    @Override
                    public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> ModelInvoker<C, R> invoker(
                            CF config, Class<C> commandType) {
                        selectedModel.set(config);
                        return command -> null;
                    }

                    @Override
                    public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> R invoke(
                            CF config, Class<C> commandType, java.util.function.Supplier<C> command) {
                        throw new AssertionError("a single invocation is not part of this contract");
                    }

                    @Override
                    public boolean supports(ModelProtocol protocol, Class<? extends ModelCommand<?, ?>> commandType) {
                        return true;
                    }
                })
                .workspaceResolver(new DefaultWorkspaceResolver(List.of(new LocalWorkspaceProvider())))
                .scopeMcpProvider(config -> {
                    selectedMcp.set(config);
                    return McpToolScope.EMPTY;
                })
                .defaultRuntimeFactory((invoker, workspace, scope) -> execution -> execution)
                .build();
        Execution original = execution();
        Execution restored = mapper.readValue(mapper.writeValueAsString(original), Execution.class);
        agent.execute(restored);

        assertEquals(List.of("model:2113133924577333249:7", "mcp:99:3"), references);
        assertSame(model, selectedModel.get());
        assertSame(mcp, selectedMcp.get());
        String snapshot = mapper.writeValueAsString(restored);
        assertEquals(mapper.readTree(mapper.writeValueAsString(original)), mapper.readTree(snapshot));
        assertFalse(snapshot.contains("model-secret-canary"));
        assertFalse(snapshot.contains("mcp-secret-canary"));
    }

    @Test
    void explicitModelReferenceRequiresAProvider() {
        ChatAgent agent = DefaultChatAgent.builder().build();
        assertThrows(IllegalStateException.class, () -> agent.resolveModelConfig(execution().getAgentRequest()));
    }

    @Test
    void missingModelRevisionIsReportedAsUnavailable() {
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> null).build();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> agent.resolveModelConfig(execution().getAgentRequest()));
        assertTrue(failure.getMessage().contains("version=7"));
    }

    /**
     * No application-level model exists to fall back to: the reference is the only way a run names
     * the model it uses.
     */
    @Test
    void aRequestWithoutAReferenceIsRejected() {
        ChatAgent agent = DefaultChatAgent.builder()
                .modelConfigSensitiveDataProvider((id, version) -> TextModelConfig.builder().build()).build();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> agent.resolveModelConfig(AgentRequest.builder().build()));
        assertTrue(failure.getMessage().contains("modelConfigSpec"));
    }

    @Test
    void explicitMcpReferenceRequiresAProvider() {
        ChatAgent agent = DefaultChatAgent.builder().build();
        assertThrows(IllegalStateException.class, () -> agent.openMcpScope(execution(), null));
    }

    @Test
    void missingMcpRevisionCannotSilentlyRemoveTools() {
        ChatAgent agent = DefaultChatAgent.builder().mcpConfigSensitiveDataProvider((id, version) -> null).build();
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> agent.openMcpScope(execution(), null));
        assertTrue(failure.getMessage().contains("version=3"));
    }

    @Test
    void absentMcpReferenceAndResolvedEmptyServersIntentionallyUseEmptyScope() {
        ChatAgent agent = DefaultChatAgent.builder().mcpConfigSensitiveDataProvider((id, version) -> new McpConfig()).build();
        assertSame(McpToolScope.EMPTY, agent.openMcpScope(execution(), null));
        Execution withoutMcp = Execution.builder().agentRequest(AgentRequest.builder().build()).build();
        assertSame(McpToolScope.EMPTY, DefaultChatAgent.builder().build().openMcpScope(withoutMcp, null));
    }

    private static Execution execution() {
        return Execution.builder().id("sensitive-test").executionState(ExecutionState.SUSPENDED)
                .agentRequest(AgentRequest.builder().modelConfigSpec(MODEL).mcpConfigSpec(MCP).build()).build();
    }

    private static McpConfig servers() {
        McpConfig config = new McpConfig();
        config.setMcp(List.of(new McpConfig.MCP("test", null, McpTransport.STREAMABLE_HTTP,
                new McpConfig.StreamableHttp("https://example.invalid", Map.of("Authorization", "mcp-secret-canary"), null, null), 100)));
        return config;
    }
}
