package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conf.AnthropicOptions;
import com.summit.core.conf.CompactModelConfig;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.CheckpointSaver;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.json.ExecutionJson;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.tool.ToolExecution;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import com.summit.runtime.model.DefaultModelGateway;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestCompactModelResolverTest {
    /** Summarization semantics come from the framework, never from the chat request's effort. */
    private static final ModelBehavior COMPACT_BEHAVIOR = ModelBehavior.COMPACT;

    private RequestCompactModelResolver resolver(SensitiveDataProvider<ModelConfig> configurations) {
        return new RequestCompactModelResolver(configurations);
    }

    private TextModelConfig current(String name, ModelProtocol protocol) {
        return TextModelConfig.builder().baseUrl("https://" + name + ".example/v1").apiKey(name + "-key")
                .modelName(name).protocol(protocol).timeout(Duration.ofSeconds(17)).maxTokens(5000)
                .reasoningEffort("high").returnThinking(true).sendThinking(true).maxRetries(2)
                .compactModel(null)
                .anthropicOptions(new AnthropicOptions("adaptive", null, true, "1h", true))
                .reuseModelForCompaction(true).build();
    }

    private AgentRequest request(long id, int version) {
        return AgentRequest.builder().contextSpec(ContextSpec.builder().context(List.of(UserMessageEntity.from("history"))).build())
                .modelConfigSpec(new SensitiveDataSpec(id, version)).build();
    }

    @Test
    void reuseKeepsTheRequestConnectionAndTakesSummarizationSemanticsFromTheFramework() {
        TextModelConfig config = current("request-model", ModelProtocol.OPENAI);
        RequestCompactModelResolver resolver = resolver((id, version) -> {
            assertEquals(7L, id.longValue());
            assertEquals(3, version);
            return config;
        });

        TextModelConfig summary = resolver.resolve(request(7, 3)).config();

        // 连接、凭据、超时与重试仍来自这条请求的精确版本
        assertEquals(config.getBaseUrl(), summary.getBaseUrl());
        assertEquals("request-model-key", summary.getApiKey());
        assertEquals("request-model", summary.getModelName());
        assertEquals(config.getTimeout(), summary.getTimeout());
        assertEquals(config.getMaxRetries(), summary.getMaxRetries());
        // 调用语义来自压缩档：对话的 high / returnThinking / 5000 上限一个都不许漏进来
        assertEquals(32768, summary.getMaxTokens());
        assertNull(summary.getReasoningEffort());
        assertFalse(summary.isReturnThinking());
        assertFalse(summary.isSendThinking());
        assertEquals(COMPACT_BEHAVIOR.anthropicOptions(), summary.getAnthropicOptions());
        assertEquals(ModelProtocol.OPENAI, summary.getProtocol());
    }

    @Test
    void reuseRetainsTheRequestProtocolAndTakesPrecedenceOverIndependentSettings() {
        TextModelConfig anthropic = current("claude-model", ModelProtocol.ANTHROPIC)
                .toBuilder().compactModel(new CompactModelConfig(null, null, null)).build();
        TextModelConfig anthropicSummary = resolver((id, version) -> anthropic).resolve(request(1, 1)).config();

        TextModelConfig openai = current("business-model", ModelProtocol.OPENAI);
        TextModelConfig openaiSummary = resolver((id, version) -> openai).resolve(request(2, 1)).config();

        assertEquals(ModelProtocol.ANTHROPIC, anthropicSummary.getProtocol());
        assertEquals("claude-model", anthropicSummary.getModelName());
        assertEquals(COMPACT_BEHAVIOR.maxTokens(), anthropicSummary.getMaxTokens());
        assertEquals(ModelProtocol.OPENAI, openaiSummary.getProtocol());
        assertEquals("business-model", openaiSummary.getModelName());
        assertNull(openaiSummary.getReasoningEffort());
    }

    @Test
    void independentConnectionIsExplicitAndDoesNotBorrowMainCredentials() {
        for (ModelProtocol protocol : ModelProtocol.values()) {
            TextModelConfig config = current("main", protocol).toBuilder().reuseModelForCompaction(false)
                    .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key", "summary-model")).build();
            TextModelConfig compact = resolver((id, version) -> config).resolve(request(1, 1)).config();

            assertEquals("https://compact.example/v1", compact.getBaseUrl());
            assertEquals("compact-key", compact.getApiKey());
            assertEquals("summary-model", compact.getModelName());
            // 摘要请求说它所服务请求的协议：模型名里的点号或前缀不能替它选线路
            assertEquals(protocol, compact.getProtocol());
            assertEquals(config.getTimeout(), compact.getTimeout());
            assertEquals(COMPACT_BEHAVIOR.maxTokens(), compact.getMaxTokens());
            assertFalse(compact.isSendThinking());
            assertNull(compact.getReasoningEffort());
        }
    }

    @Test
    void theEndpointSwitchTravelsWithBothCompactionConnections() {
        TextModelConfig reused = current("main", ModelProtocol.OPENAI).toBuilder().appendEndpoint(true).build();
        assertTrue(resolver((id, version) -> reused).resolve(request(1, 1)).config().getAppendEndpoint());

        TextModelConfig independent = current("main", ModelProtocol.OPENAI).toBuilder()
                .reuseModelForCompaction(false).appendEndpoint(true)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key", "summary-model"))
                .build();
        assertTrue(resolver((id, version) -> independent).resolve(request(2, 1)).config().getAppendEndpoint());
    }

    @Test
    void anIndependentConnectionMayStateItsOwnEndpointForm() {
        TextModelConfig complete = current("main", ModelProtocol.OPENAI).toBuilder()
                .reuseModelForCompaction(false).appendEndpoint(true)
                .compactModel(new CompactModelConfig("https://compact.example/v1/chat/completions",
                        "compact-key", "summary-model", false))
                .build();

        assertEquals(Boolean.FALSE,
                resolver((id, version) -> complete).resolve(request(1, 1)).config().getAppendEndpoint());
    }

    @Test
    void anIndependentConnectionMayStateItsOwnSummaryStrength() {
        TextModelConfig preset = current("main", ModelProtocol.OPENAI).toBuilder()
                .reuseModelForCompaction(false)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key",
                        "summary-model", null, null, "minimal"))
                .build();
        TextModelConfig summary = resolver((id, version) -> preset).resolve(request(1, 1)).config();

        // 强度按调用方声明的透传，摘要的其余语义仍是压缩档
        assertEquals("minimal", summary.getReasoningEffort());
        assertEquals(COMPACT_BEHAVIOR.maxTokens(), summary.getMaxTokens());
        assertFalse(summary.isReturnThinking());
        assertFalse(summary.isSendThinking());

        // 自定义强度原样透传，不按预设白名单改写
        TextModelConfig custom = current("main", ModelProtocol.OPENAI).toBuilder()
                .reuseModelForCompaction(false)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key",
                        "summary-model", null, null, "ultra"))
                .build();
        assertEquals("ultra", resolver((id, version) -> custom).resolve(request(2, 1)).config().getReasoningEffort());

        // 没声明强度的连接仍落在框架缺省的摘要语义上
        TextModelConfig plain = current("main", ModelProtocol.OPENAI).toBuilder()
                .reuseModelForCompaction(false)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key", "summary-model"))
                .build();
        TextModelConfig plainSummary = resolver((id, version) -> plain).resolve(request(3, 1)).config();
        assertNull(plainSummary.getReasoningEffort());
        assertEquals(COMPACT_BEHAVIOR.anthropicOptions(), plainSummary.getAnthropicOptions());
    }

    @Test
    void anAnthropicSummaryInfersThinkingFromItsStrengthAndUnusableStrengthsAreRefused() {
        TextModelConfig anthropic = current("main", ModelProtocol.ANTHROPIC).toBuilder()
                .reuseModelForCompaction(false)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key",
                        "claude-sonnet-4-5", null, null, "high"))
                .build();
        TextModelConfig summary = resolver((id, version) -> anthropic).resolve(request(1, 1)).config();

        assertEquals("high", summary.getReasoningEffort());
        // 思考模式留给 Anthropic 按强度推，不再钉成 disabled；前缀缓存仍开着
        assertNull(summary.getAnthropicOptions().thinkingType());
        assertTrue(summary.getAnthropicOptions().promptCache());

        // 形态不合法与手动预算模型上的自定义强度都在解析时就被拒
        for (String unusable : List.of("two words", "ultra")) {
            TextModelConfig broken = current("main", ModelProtocol.ANTHROPIC).toBuilder()
                    .reuseModelForCompaction(false)
                    .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key",
                            "claude-sonnet-4-5", null, null, unusable))
                    .build();
            assertThrows(IllegalArgumentException.class,
                    () -> resolver((id, version) -> broken).resolve(request(2, 1)));
        }
    }

    @Test
    void partialIndependentConfigurationAndUnavailableRevisionsNeverFallBack() {
        for (CompactModelConfig partial : List.of(
                new CompactModelConfig(null, "key", "summary"),
                new CompactModelConfig("https://compact.example", " ", "summary"),
                new CompactModelConfig("https://compact.example", "key", null))) {
            TextModelConfig config = current("main", ModelProtocol.OPENAI).toBuilder()
                    .reuseModelForCompaction(false).compactModel(partial).build();
            assertThrows(IllegalArgumentException.class, () -> resolver((id, version) -> config).resolve(request(1, 1)));
        }
        assertThrows(IllegalStateException.class, () -> resolver((id, version) -> null).resolve(request(1, 2)));
        assertThrows(IllegalStateException.class, () -> resolver(null).resolve(request(1, 2)));
    }

    /**
     * No application-level compact model exists: a request that neither reuses its connection nor
     * names an independent one has nothing to summarize with.
     */
    @Test
    void aRequestThatNamesNoCompactModelIsRejected() {
        TextModelConfig config = current("main", ModelProtocol.OPENAI).toBuilder().reuseModelForCompaction(false).build();
        assertThrows(IllegalStateException.class, () -> resolver((id, version) -> config).resolve(request(1, 1)));
    }

    @Test
    void aRequestWithoutAReferenceCannotCompact() {
        TextModelConfig config = current("main", ModelProtocol.OPENAI);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> resolver((id, version) -> config).resolve(AgentRequest.builder().build()));
        assertTrue(failure.getMessage().contains("modelConfigSpec"));
    }

    /**
     * The retry budget travels with the resolution instead of being wrapped into a fake model.
     */
    @Test
    void theRetryBudgetFollowsTheResolvedConfiguration() {
        TextModelConfig config = current("main", ModelProtocol.OPENAI);
        RequestCompactModelResolver.CompactionModel resolved = resolver((id, version) -> config).resolve(request(1, 1));

        ModelRetryConfig retry = resolved.retryConfig();
        assertNotNull(retry);
        assertTrue(retry.isEnabled());
        assertEquals(2, retry.getMaxRetries());

        TextModelConfig noRetries = config.toBuilder().maxRetries(0).build();
        assertNull(resolver((id, version) -> noRetries).resolve(request(1, 1)).retryConfig());
    }

    @Test
    void automaticAndToolCompactionResolveTheirOwnExecutionAndKeepCredentialsOutOfSnapshots() throws Exception {
        TextModelConfig first = current("first", ModelProtocol.OPENAI);
        TextModelConfig second = current("second", ModelProtocol.OPENAI);
        Map<Long, TextModelConfig> configs = Map.of(1L, first, 2L, second);
        RequestCompactModelResolver resolver = resolver((id, version) -> configs.get(id.longValue()));

        InMemoryActiveExecutionRegistry executions = new InMemoryActiveExecutionRegistry();
        Execution automatic = Execution.create(request(1, 1), "test");
        automatic.setMessages(new ArrayList<>(List.of(UserMessageEntity.from("history"))));
        Execution tool = Execution.create(request(2, 1), "test");
        executions.save(tool);

        List<String> served = new ArrayList<>();
        ContextUsageReporter usage = new ContextUsageReporter(new DefaultTokenizer(),
                new ContextEventPublisher(List.of()), 1);
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        DefaultModelCompacter compacter = DefaultModelCompacter.builder()
                .compactionModels(resolver::resolve)
                .modelGateway(gateway(served))
                .executions(executions)
                .conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();

        assertTrue(compacter.compact(new ContextCompactRequest(automatic, null)));
        assertTrue(compacter.execute(ToolExecution.builder().executionId(tool.getId()).args("history").build()).isSuccess());
        assertEquals(List.of("first", "second"), served);
        String snapshot = ExecutionJson.newObjectMapper().writeValueAsString(automatic);
        assertTrue(ExecutionJson.newObjectMapper().writeValueAsString(first).contains("first-key"));
        assertFalse(snapshot.contains("first-key"));
        assertThrows(IllegalStateException.class, () -> compacter.execute(ToolExecution.builder().executionId("missing").build()));
    }

    private static ModelGateway gateway(List<String> served) {
        ModelProvider<TextModelConfig, ChatModel> provider = new ModelProvider<>() {
            @Override
            public ModelProtocol protocol() {
                return ModelProtocol.OPENAI;
            }

            @Override
            public Class<TextModelConfig> configType() {
                return TextModelConfig.class;
            }

            @Override
            public Class<ChatModel> modelType() {
                return ChatModel.class;
            }

            @Override
            public ChatModel create(TextModelConfig config) {
                served.add(config.getModelName());
                return request -> ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder()
                        .text("{\"summary\":\"" + config.getModelName() + "\"}").build()).build();
            }
        };
        return DefaultModelGateway.withBuiltInBindings(List.of(provider));
    }
}
