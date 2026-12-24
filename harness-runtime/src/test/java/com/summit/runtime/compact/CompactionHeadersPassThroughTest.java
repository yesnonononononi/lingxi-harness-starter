package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.CompactModelConfig;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.tool.ToolExecution;
import com.summit.core.agent.Execution;
import com.summit.core.runtime.loop.ExecutionRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class CompactionHeadersPassThroughTest {

    @Test
    void reusedCompactionModelForwardsPrimaryStaticAndDynamicHeaders() throws Exception {
        TextModelConfig primary = TextModelConfig.builder()
                .protocol(ModelProtocol.OPENAI)
                .baseUrl("https://primary.example/v1/chat/completions")
                .apiKey("k1")
                .modelName("m1")
                .reuseModelForCompaction(true)
                .headers(Map.of("X-Primary-Static", "1"))
                .build();

        AgentRequest request = AgentRequest.builder()
                .executionId("exec-1")
                .modelConfigSpec(SensitiveDataSpec.builder().id(1L).version(1).build())
                .requestHeaders(Map.of("Command-Session-id", "sess-primary"))
                .compactRequestHeaders(Map.of("Command-Session-id", "sess-compact"))
                .build();

        AtomicReference<TextModelConfig> invokedConfig = new AtomicReference<>();
        AtomicReference<ModelChatCommand> invokedCommand = new AtomicReference<>();
        runCompaction(primary, request, invokedConfig, invokedCommand);

        assertEquals(Map.of("X-Primary-Static", "1"), invokedConfig.get().headersOrEmpty());
        assertEquals(Map.of("Command-Session-id", "sess-primary"), invokedCommand.get().requestHeaders());
        assertEquals(Map.of("Command-Session-id", "sess-primary"), invokedCommand.get().chatRequest().headersOrEmpty());
    }

    @Test
    void dedicatedCompactionModelUsesItsOwnStaticAndDynamicHeadersWithoutPrimaryLeakage() throws Exception {
        TextModelConfig primary = TextModelConfig.builder()
                .protocol(ModelProtocol.OPENAI)
                .baseUrl("https://primary.example/v1/chat/completions")
                .apiKey("k1")
                .modelName("m1")
                .reuseModelForCompaction(false)
                .headers(Map.of("X-Primary-Static", "1"))
                .compactModel(new CompactModelConfig(
                        "https://compact.example/v1/chat/completions", "k2", "m2", false,
                        Map.of("X-Compact-Static", "2"), null))
                .build();

        AgentRequest request = AgentRequest.builder()
                .executionId("exec-2")
                .modelConfigSpec(SensitiveDataSpec.builder().id(1L).version(1).build())
                .requestHeaders(Map.of("Command-Session-id", "sess-primary"))
                .compactRequestHeaders(Map.of("Command-Session-id", "sess-compact"))
                .build();

        AtomicReference<TextModelConfig> invokedConfig = new AtomicReference<>();
        AtomicReference<ModelChatCommand> invokedCommand = new AtomicReference<>();
        runCompaction(primary, request, invokedConfig, invokedCommand);

        assertEquals(Map.of("X-Compact-Static", "2"), invokedConfig.get().headersOrEmpty());
        assertEquals(Map.of("Command-Session-id", "sess-compact"), invokedCommand.get().requestHeaders());
        assertEquals(Map.of("Command-Session-id", "sess-compact"), invokedCommand.get().chatRequest().headersOrEmpty());
    }

    private void runCompaction(TextModelConfig storedConfig,
                               AgentRequest request,
                               AtomicReference<TextModelConfig> invokedConfig,
                               AtomicReference<ModelChatCommand> invokedCommand) {
        RequestCompactModelResolver resolver = new RequestCompactModelResolver((id, version) -> storedConfig);
        ModelGateway gateway = new ModelGateway() {
            @Override
            public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> ModelInvoker<C, R> invoker(CF config, Class<C> commandType) {
                throw new UnsupportedOperationException();
            }

            @Override
            @SuppressWarnings("unchecked")
            public <CF extends ModelConfig, R, C extends ModelCommand<CF, R>> R invoke(CF config, Class<C> commandType, Supplier<C> command) {
                invokedConfig.set((TextModelConfig) config);
                invokedCommand.set((ModelChatCommand) command.get());
                return (R) ChatResponseEntity.builder()
                        .aiMessageEntity(AiMessageEntity.builder().text("<summary>done</summary>").build())
                        .build();
            }
        };
        Execution execution = Execution.builder().id(request.getExecutionId()).agentRequest(request).build();
        ExecutionRepository repo = new ExecutionRepository() {
            @Override public void save(Execution e) {}
            @Override public Optional<Execution> findById(String id) { return Optional.of(execution); }
            @Override public com.summit.core.runtime.loop.ExecutionControlSignal register(String executionId) {
                throw new UnsupportedOperationException();
            }
            @Override public void unregister(com.summit.core.runtime.loop.ExecutionControlSignal signal) {}
            @Override public void requireSuspend(String executionId) {}
            @Override public void requireCancel(String executionId) {}
        };
        DefaultModelCompacter compacter = DefaultModelCompacter.builder()
                .compactionModels(resolver::resolve)
                .modelGateway(gateway)
                .contextAttachmentProvider(id -> Optional.empty())
                .executions(repo)
                .build();
        compacter.execute(ToolExecution.builder()
                .executionId(request.getExecutionId())
                .args("{\"context\":\"history\"}")
                .build());
    }
}
