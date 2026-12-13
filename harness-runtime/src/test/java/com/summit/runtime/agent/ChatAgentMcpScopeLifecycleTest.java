package com.summit.runtime.agent;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.conf.McpConfig;
import com.summit.core.conf.McpTransport;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conversation.event.ExecutionErrorEvent;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpSession;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.mcp.ScopeMcpProvider;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.runtime.RuntimeFactory;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.runtime.loop.DefaultExecutionController;
import com.summit.runtime.loop.DefaultRuntimeLifeStyleManager;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The MCP scope belongs to the execution, not to one attempt: a resume reuses the scope its
 * suspension kept, and only a terminal state releases it.
 */
class ChatAgentMcpScopeLifecycleTest {

    private final AtomicInteger opened = new AtomicInteger();
    private final AtomicInteger closed = new AtomicInteger();

    @Test
    void initializationFailureUsesTheUnifiedEntryAndReleasesItsScope() {
        InMemoryActiveExecutionRegistry repository = new InMemoryActiveExecutionRegistry();
        List<ExecutionErrorEvent> errors = new ArrayList<>();
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of(new RuntimeListener() {
            @Override public int order() { return 0; }
            public void onExecutionError(ExecutionErrorEvent event) {
                assertTrue(repository.findById(event.executionId()).isEmpty(), "the terminal snapshot must be saved first");
                errors.add(event);
            }
        }));
        IllegalStateException failure = new IllegalStateException("runtime initialization failed");
        TestAgent agent = new TestAgent((invoker, workspace, scope) -> { throw failure; },
                config -> McpToolScope.of(List.of(session())), repository, events);
        Execution execution = agent.createExecution(request("initialization").getAgentRequest());
        assertTrue(repository.findById(execution.getId()).isPresent());

        assertSame(failure, assertThrows(IllegalStateException.class, () -> agent.execute(execution)));
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(1, errors.size());
        assertEquals("runtime initialization failed", errors.getFirst().getErrMsg());
        assertEquals(1, closed.get());
        assertThrows(IllegalStateException.class, () -> agent.execute(execution));
        assertEquals(1, errors.size());
    }

    @Test
    void failedResumeInitializationKeepsItsSuspendedStateAndScope() {
        InMemoryActiveExecutionRegistry repository = new InMemoryActiveExecutionRegistry();
        AtomicInteger errors = new AtomicInteger();
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of(new RuntimeListener() {
            @Override public int order() { return 0; }
            public void onExecutionError(ExecutionErrorEvent event) { errors.incrementAndGet(); }
        }));
        IllegalStateException failure = new IllegalStateException("runtime initialization failed");
        TestAgent agent = new TestAgent((invoker, workspace, scope) -> { throw failure; },
                config -> McpToolScope.of(List.of(session())), repository, events);
        Execution execution = request("suspended");
        execution.setExecutionState(ExecutionState.SUSPENDED);
        repository.save(execution);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> agent.execute(execution)));
        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(ExecutionState.SUSPENDED, repository.findById(execution.getId()).orElseThrow().getExecutionState());
        assertEquals(0, errors.get());
        assertEquals(0, closed.get());
    }

    @Test
    void resumeReusesTheScopeKeptByTheSuspension() {
        TestAgent agent = agent(ExecutionState.SUSPENDED);

        agent.execute(request("e-1"));
        agent.execute(request("e-1"));

        assertEquals(1, opened.get(), "the second attempt must not open a new session");
        assertEquals(0, closed.get(), "a suspension keeps its scope");
    }

    @Test
    void terminalStateReleasesTheScope() {
        TestAgent agent = agent(ExecutionState.COMPLETED);

        agent.execute(request("e-1"));

        assertEquals(1, closed.get());
    }

    @Test
    void aResumedAttemptReusesTheVerySameScopeAndATerminalStateReleasesIt() {
        ToolDefinition<ToolExecutor> visible = ToolDefinition.<ToolExecutor>builder()
                .id("visible").name("visible").description("Visible tool").parametersJsonSchema("{}")
                .maxOutput(64).timeout(5L).executor(ignored -> ToolExecuteResult.success("ok")).build();
        ToolDefinition<ToolExecutor> hidden = ToolDefinition.<ToolExecutor>builder()
                .id("hidden").name("hidden").description("Hidden tool").parametersJsonSchema("{}")
                .maxOutput(64).timeout(5L).executor(ignored -> ToolExecuteResult.success("ok")).build();
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<McpToolScope> firstAttempt = new AtomicReference<>();
        RuntimeFactory factory = (invoker, workspace, scope) -> execution -> {
            if (attempts.incrementAndGet() == 1) {
                firstAttempt.set(scope);
                // Every tool of the scope stays callable: nothing is withheld until a lookup.
                assertEquals(List.of("hidden", "visible"), scope.getTools().stream()
                        .map(ToolDefinition::name).sorted().toList());
                execution.setExecutionState(ExecutionState.SUSPENDED);
            } else {
                assertSame(firstAttempt.get(), scope, "a resume must reuse the scope its suspension kept");
                execution.setExecutionState(ExecutionState.COMPLETED);
            }
            return execution;
        };
        TestAgent agent = new TestAgent(factory, config -> {
            opened.incrementAndGet();
            return McpToolScope.of(List.of(new McpSession() {
                public String name() { return "scope-server"; }
                public List<ToolDefinition<? extends ToolExecutor>> tools() { return List.of(visible, hidden); }
                public void close() { closed.incrementAndGet(); }
            }));
        });
        Execution execution = request("retained");

        agent.execute(execution);
        assertEquals(1, opened.get());
        assertEquals(0, closed.get(), "a suspension keeps its scope");

        agent.execute(execution);

        assertEquals(2, attempts.get());
        assertEquals(1, opened.get());
        assertEquals(1, closed.get(), "the terminal state releases the scope");
    }

    @Test
    void aRequestWithoutMcpNeverOpensASession() {
        TestAgent agent = agent(ExecutionState.COMPLETED);

        agent.execute(Execution.builder()
                .id("e-2").agentId("a")
                .executionState(ExecutionState.CREATED)
                .messages(new ArrayList<>(List.of(UserMessageEntity.from("task"))))
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(List.of(UserMessageEntity.from("task")))
                                .build())
                        .build())
                .build());

        assertEquals(0, opened.get());
        assertEquals(0, closed.get());
    }

    @Test
    void declaredServersWithoutARegisterFailInitialization() {
        TestAgent agent = agentWithoutRegister(ExecutionState.COMPLETED);
        Execution execution = request("e-3");
        assertThrows(IllegalStateException.class, () -> agent.execute(execution));
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());

        assertEquals(0, opened.get(), "no register means no session can be opened");
        assertEquals(0, closed.get());
    }

    @Test
    void resolvedWorkspaceReachesProviderAndSuspensionKeepsItsScope() {
        java.util.concurrent.atomic.AtomicReference<Workspace> seen = new java.util.concurrent.atomic.AtomicReference<>();
        ScopeMcpProvider provider = new ScopeMcpProvider() {
            public McpToolScope openScope(@NonNull McpConfig config) { throw new AssertionError("missing workspace"); }
            public McpToolScope openScope(@NonNull McpConfig config, Workspace workspace) {
                opened.incrementAndGet(); seen.set(workspace);
                return McpToolScope.of(List.of(session()));
            }
        };
        TestAgent agent = new TestAgent(factory(ExecutionState.SUSPENDED), provider);
        agent.workspace = new com.summit.runtime.workspace.LocalWorkspaceProvider().resolve(
                new com.summit.core.workspace.BasicWorkspaceSpec("local", java.nio.file.Path.of(".").toAbsolutePath().toString(), Map.of()));
        Execution execution = request("workspace-propagation");
        agent.execute(execution);
        assertSame(agent.workspace, seen.get());
        agent.execute(execution);
        assertEquals(1, opened.get());
        assertEquals(0, closed.get());
    }

    private TestAgent agent(ExecutionState terminalState) {
        ScopeMcpProvider scopeMcpProvider = config -> {
            opened.incrementAndGet();
            return McpToolScope.of(List.of(session()));
        };
        return new TestAgent(factory(terminalState), scopeMcpProvider);
    }

    private TestAgent agentWithoutRegister(ExecutionState terminalState) {
        return new TestAgent(factory(terminalState), null);
    }

    private static RuntimeFactory factory(ExecutionState terminalState) {
        return (invoker, workspace, scope) -> execution -> {
            execution.setExecutionState(terminalState);
            return execution;
        };
    }

    private McpSession session() {
        return new McpSession() {
            public String name() { return "test-server"; }

            public List<ToolDefinition<? extends ToolExecutor>> tools() { return List.of(); }

            public void close() { closed.incrementAndGet(); }
        };
    }

    private static Execution request(String executionId) {
        return Execution.builder()
                .id(executionId).agentId("a")
                .executionState(ExecutionState.CREATED)
                .messages(new ArrayList<>(List.of(UserMessageEntity.from("task"))))
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(List.of(UserMessageEntity.from("task")))
                                .build())
                        .mcpConfigSpec(SensitiveDataSpec.builder().id(99L).version(3).build())
                        .build())
                .build();
    }

    private static McpConfig mcpConfig() {
        McpConfig config = new McpConfig();
        config.setMcp(List.of(new McpConfig.MCP("test-server", null, McpTransport.STREAMABLE_HTTP,
                new McpConfig.StreamableHttp("https://test.example/mcp", Map.of(),
                        Duration.ofSeconds(3), Duration.ofSeconds(4)),
                100)));
        return config;
    }

    /** Minimal agent: no model, no workspace, only the MCP scope lifecycle under test. */
    private static final class TestAgent extends ChatAgent {
        private Workspace workspace;
        private TestAgent(RuntimeFactory factory, ScopeMcpProvider register) {
            this(factory, register, new InMemoryActiveExecutionRegistry(), new RuntimeEventPublisher(List.of()));
        }

        private TestAgent(RuntimeFactory factory, ScopeMcpProvider register,
                          InMemoryActiveExecutionRegistry repository, RuntimeEventPublisher events) {
            super(factory, gateway(), null, register, repository,
                    new DefaultExecutionController(() -> null, repository, events, new DefaultRuntimeLifeStyleManager(events)),
                    (id, version) -> mcpConfig(), null);
        }

        @Override
        public String id() {
            return "test-agent";
        }

        @Override
        protected Workspace resolveWorkspace(AgentRequest request) {
            return workspace;
        }

        @Override
        protected TextModelConfig resolveModelConfig(AgentRequest agentRequest) {
            return TextModelConfig.builder().protocol(ModelProtocol.OPENAI).modelName("test-model").build();
        }

        private static ModelGateway gateway() {
            return new ModelGateway() {
                @Override
                public <CF extends com.summit.core.conf.ModelConfig, R, C extends ModelCommand<CF, R>>
                ModelInvoker<C, R> invoker(CF config, Class<C> commandType) {
                    return command -> null;
                }

                @Override
                public <CF extends com.summit.core.conf.ModelConfig, R, C extends ModelCommand<CF, R>> R invoke(
                        CF config, Class<C> commandType, java.util.function.Supplier<C> command) {
                    throw new AssertionError("a single invocation is not part of this contract");
                }

                @Override
                public boolean supports(ModelProtocol protocol, Class<? extends ModelCommand<?, ?>> commandType) {
                    return true;
                }
            };
        }
    }
}
