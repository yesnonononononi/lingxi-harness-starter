package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.json.ExecutionJson;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.tool.ToolExecution;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import com.summit.core.conversation.event.ContextEventPublisher;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

class RequestCompactModelResolverTest {
    /** Summarization profile: its own budget, no thinking — never the chat request's effort. */
    private static final ModelBehavior COMPACT_BEHAVIOR = ModelBehavior.of(ModelConfig.builder()
            .maxTokens(4096).reasoningEffort("off").returnThinking(false).sendThinking(false)
            .anthropicOptions(new ModelConfig.AnthropicOptions("disabled", null, true, "5m", true)).build());
    private final List<ModelConfig> selected = new ArrayList<>();
    private final List<ModelProvider<ChatModel>> providerList = new ArrayList<>();
    private final ChatModel fallback = request -> { throw new AssertionError("Application compact model must not be called"); };

    private ModelProviderRegistry<ChatModel> providers() {
        return new ModelProviderRegistry<>(providerList);
    }

    private RequestCompactModelResolver resolver(SensitiveDataProvider<ModelConfig> configurations) {
        return new RequestCompactModelResolver(ModelConfig.builder().modelName("application").protocol(ModelProtocol.OPENAI).build(),
                COMPACT_BEHAVIOR, configurations, providers(), fallback);
    }

    private void register(ModelProtocol protocol) {
        providerList.add(new ModelProvider<>() {
            public ModelProtocol protocol() { return protocol; }
            public ChatModel create(ModelConfig config) {
                selected.add(config);
                return request -> ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder()
                        .text("{\"summary\":\"" + config.getModelName() + "\"}").build()).build();
            }
        });
    }

    private ModelConfig current(String name, ModelProtocol protocol) {
        return ModelConfig.builder().baseUrl("https://" + name + ".example/v1").apiKey(name + "-key")
                .modelName(name).protocol(protocol).timeout(Duration.ofSeconds(17)).maxTokens(5000)
                .reasoningEffort("high").returnThinking(true).sendThinking(true).maxRetries(2)
                .anthropicOptions(new ModelConfig.AnthropicOptions("adaptive", null, true, "1h", true))
                .reuseModelForCompaction(true).build();
    }

    private AgentRequest request(long id, int version) {
        return AgentRequest.builder().contextSpec(ContextSpec.builder().context(List.of(UserMessageEntity.from("history"))).build())
                .modelConfigSpec(new SensitiveDataSpec(id, version)).build();
    }

    @Test
    void reuseKeepsTheRequestConnectionAndTakesCallSemanticsFromTheCompactProfile() {
        register(ModelProtocol.OPENAI);
        ModelConfig config = current("request-model", ModelProtocol.OPENAI);
        RequestCompactModelResolver resolver = resolver((id, version) -> {
            assertEquals(7L, id.longValue());
            assertEquals(3, version);
            return config;
        });
        resolver.resolve(request(7, 3));
        ModelConfig summary = selected.getFirst();
        // 连接、凭据、超时与重试仍来自这条请求的精确版本
        assertEquals(config.getBaseUrl(), summary.getBaseUrl());
        assertEquals("request-model-key", summary.getApiKey());
        assertEquals("request-model", summary.getModelName());
        assertEquals(config.getTimeout(), summary.getTimeout());
        assertEquals(config.getMaxRetries(), summary.getMaxRetries());
        // 调用语义来自压缩档：对话的 high / returnThinking / 5000 上限一个都不许漏进来
        assertEquals(4096, summary.getMaxTokens());
        assertEquals("off", summary.getReasoningEffort());
        assertFalse(summary.isReturnThinking());
        assertFalse(summary.isSendThinking());
        assertEquals(COMPACT_BEHAVIOR.anthropicOptions(), summary.getAnthropicOptions());
        assertEquals(ModelProtocol.OPENAI, summary.getProtocol());
    }

    @Test
    void reuseRetainsTheRequestProtocolAndTakesPrecedenceOverIndependentSettings() {
        register(ModelProtocol.OPENAI);
        register(ModelProtocol.ANTHROPIC);
        ModelConfig anthropic = current("claude-model", ModelProtocol.ANTHROPIC)
                .toBuilder().compactModel(new ModelConfig.CompactModelConfig(null, null, null)).build();
        resolver((id, version) -> anthropic).resolve(request(1, 1));
        ModelConfig openai = current("business-model", ModelProtocol.OPENAI);
        resolver((id, version) -> openai).resolve(request(2, 1));
        assertEquals(ModelProtocol.ANTHROPIC, selected.getFirst().getProtocol());
        assertEquals("claude-model", selected.getFirst().getModelName());
        assertEquals(COMPACT_BEHAVIOR.maxTokens(), selected.getFirst().getMaxTokens());
        assertEquals(ModelProtocol.OPENAI, selected.getLast().getProtocol());
        assertEquals("business-model", selected.getLast().getModelName());
        assertEquals("off", selected.getLast().getReasoningEffort());
    }

    @Test
    void independentConnectionIsExplicitAndDoesNotBorrowMainCredentials() {
        register(ModelProtocol.OPENAI);
        register(ModelProtocol.ANTHROPIC);
        for (ModelProtocol protocol : ModelProtocol.values()) {
            ModelConfig config = current("main", protocol).toBuilder().reuseModelForCompaction(false)
                    .compactModel(new ModelConfig.CompactModelConfig("https://compact.example/v1", "compact-key", "summary-model")).build();
            resolver((id, version) -> config).resolve(request(1, 1));
            ModelConfig compact = selected.getLast();
            assertEquals("https://compact.example/v1", compact.getBaseUrl());
            assertEquals("compact-key", compact.getApiKey());
            assertEquals("summary-model", compact.getModelName());
            // 摘要请求说它所服务请求的协议：模型名里的点号或前缀不能替它选线路
            assertEquals(protocol, compact.getProtocol());
            assertEquals(config.getTimeout(), compact.getTimeout());
            assertEquals(COMPACT_BEHAVIOR.maxTokens(), compact.getMaxTokens());
            assertFalse(compact.isSendThinking());
            assertEquals("off", compact.getReasoningEffort());
        }
    }

    @Test
    void partialIndependentConfigurationAndUnavailableRevisionsNeverFallBack() {
        for (ModelConfig.CompactModelConfig partial : List.of(
                new ModelConfig.CompactModelConfig(null, "key", "summary"),
                new ModelConfig.CompactModelConfig("https://compact.example", " ", "summary"),
                new ModelConfig.CompactModelConfig("https://compact.example", "key", null))) {
            ModelConfig config = current("main", ModelProtocol.OPENAI).toBuilder().reuseModelForCompaction(false).compactModel(partial).build();
            assertThrows(IllegalArgumentException.class, () -> resolver((id, version) -> config).resolve(request(1, 1)));
        }
        assertThrows(IllegalStateException.class, () -> resolver((id, version) -> null).resolve(request(1, 2)));
        assertThrows(IllegalStateException.class, () -> resolver(null).resolve(request(1, 2)));
        assertTrue(selected.isEmpty());
    }

    @Test
    void applicationConfigAndLegacyRequestsRetainTheirSelectionRules() {
        register(ModelProtocol.OPENAI);
        RequestCompactModelResolver resolver = new RequestCompactModelResolver(current("main", ModelProtocol.OPENAI),
                COMPACT_BEHAVIOR, null, providers(), fallback);
        resolver.resolve(AgentRequest.builder().build());
        assertEquals("main", selected.getFirst().getModelName());
        assertSame(fallback, resolver((id, version) -> ModelConfig.builder().build()).resolve(request(1, 1)));
    }

    @Test
    void automaticAndToolCompactionResolveTheirOwnExecutionAndKeepCredentialsOutOfSnapshots() throws Exception {
        register(ModelProtocol.OPENAI);
        ModelConfig first = current("first", ModelProtocol.OPENAI);
        ModelConfig second = current("second", ModelProtocol.OPENAI);
        Map<Long, ModelConfig> configs = Map.of(1L, first, 2L, second);
        RequestCompactModelResolver resolver = resolver((id, version) -> configs.get(id.longValue()));
        InMemoryActiveExecutionRegistry executions = new InMemoryActiveExecutionRegistry();
        Execution automatic = Execution.create(request(1, 1), "test");
        automatic.setMessages(new ArrayList<>(List.of(UserMessageEntity.from("history"))));
        Execution tool = Execution.create(request(2, 1), "test");
        executions.save(tool);
        ContextUsageReporter usage = new ContextUsageReporter(new DefaultTokenizer(), 10_000,
                new ContextEventPublisher(List.of()), 1);
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        DefaultModelCompacter compacter = DefaultModelCompacter.builder().models(resolver::resolve).executions(executions)
                .conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();

        assertTrue(compacter.compact(new ContextCompactRequest(automatic, null)));
        assertTrue(compacter.execute(ToolExecution.builder().executionId(tool.getId()).args("history").build()).isSuccess());
        assertEquals(List.of("first", "second"), selected.stream().map(ModelConfig::getModelName).toList());
        String snapshot = ExecutionJson.newObjectMapper().writeValueAsString(automatic);
        assertTrue(ExecutionJson.newObjectMapper().writeValueAsString(first).contains("first-key"));
        assertFalse(snapshot.contains("first-key"));
        assertThrows(IllegalStateException.class, () -> compacter.execute(ToolExecution.builder().executionId("missing").build()));
    }
}
