package com.summit.harness.springbootautoconfigure.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.CompactModelConfig;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.runtime.compact.RequestCompactModelResolver;
import com.summit.runtime.model.DefaultModelGateway;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Covers the summarization semantics the framework states itself, through actual HTTP serialization:
 * no reasoning effort, no chat output budget, and Anthropic thinking disabled.
 */
class CompactReasoningWireTest {
    private final ChatRequestEntity request = ChatRequestEntity.builder()
            .messages(List.of(UserMessageEntity.from("summarize"))).build();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void compactionDropsEffortAndTheChatBudgetOnTheWire(boolean reuse) throws Exception {
        try (Endpoint endpoint = new Endpoint(); HttpClient client = HttpClient.newHttpClient()) {
            TextModelConfig main = connection(endpoint, "gpt-test", ModelProtocol.OPENAI)
                    .toBuilder()
                    .reuseModelForCompaction(reuse)
                    .compactModel(reuse ? null : new CompactModelConfig(
                            endpoint.baseUrl(), "test-key", "gpt-test"))
                    .build();
            ModelProviderConfig config = new ModelProviderConfig();
            ModelGateway gateway = DefaultModelGateway.withBuiltInBindings(
                    List.of(config.openAiChatModelProvider(client, config.netModelChatResolver())));
            RequestCompactModelResolver resolver = new RequestCompactModelResolver((id, version) -> main);
            RequestCompactModelResolver.CompactionModel compaction = resolver.resolve(AgentRequest.builder()
                    .modelConfigSpec(SensitiveDataSpec.builder().id(1L).version(1).build()).build());

            var summary = gateway.invoke(compaction.config(), ModelChatCommand.class,
                    () -> ModelChatCommand.builder()
                            .chatRequest(request)
                            .retryConfig(compaction.retryConfig())
                            .build());

            assertEquals("summary", summary.getAiMessageEntity().getText());
            assertNull(summary.getAiMessageEntity().getThinking());
            JsonNode body = endpoint.next();
            assertFalse(body.has("reasoning_effort"));
            assertFalse(body.path("stream").asBoolean());
            assertEquals(32768, body.path("max_tokens").asInt());
            assertEquals("high", main.getReasoningEffort());
            assertEquals(5000, main.getMaxTokens());
        }
    }

    @Test
    void nativeAnthropicStillDisablesThinking() throws Exception {
        try (Endpoint endpoint = new Endpoint(); HttpClient client = HttpClient.newHttpClient()) {
            TextModelConfig main = connection(endpoint, "claude-sonnet-4-6", ModelProtocol.ANTHROPIC)
                    // The endpoint is used as configured: the full Anthropic address is /messages.
                    .toBuilder().baseUrl(endpoint.baseUrl() + "/messages").build();
            ModelGateway gateway = DefaultModelGateway.withBuiltInBindings(
                    List.of(new ModelProviderConfig().anthropicChatModelProvider(client)));

            gateway.invoke(ModelBehavior.COMPACT.applyTo(main), ModelChatCommand.class,
                    () -> ModelChatCommand.builder().chatRequest(request).build());

            JsonNode body = endpoint.next();
            assertEquals("disabled", body.path("thinking").path("type").asText());
            assertFalse(body.has("output_config"));
            assertFalse(body.has("reasoning_effort"));
        }
    }

    @Test
    void aCompactModelThatStatesAStrengthSendsItOnTheWire() throws Exception {
        try (Endpoint endpoint = new Endpoint(); HttpClient client = HttpClient.newHttpClient()) {
            TextModelConfig main = connection(endpoint, "gpt-test", ModelProtocol.OPENAI)
                    .toBuilder()
                    .reuseModelForCompaction(false)
                    .compactModel(new CompactModelConfig(endpoint.baseUrl(), "test-key", "gpt-test",
                            null, null, "minimal"))
                    .build();
            ModelProviderConfig config = new ModelProviderConfig();
            ModelGateway gateway = DefaultModelGateway.withBuiltInBindings(
                    List.of(config.openAiChatModelProvider(client, config.netModelChatResolver())));
            RequestCompactModelResolver.CompactionModel compaction =
                    new RequestCompactModelResolver((id, version) -> main).resolve(AgentRequest.builder()
                            .modelConfigSpec(SensitiveDataSpec.builder().id(1L).version(1).build()).build());

            gateway.invoke(compaction.config(), ModelChatCommand.class,
                    () -> ModelChatCommand.builder().chatRequest(request)
                            .retryConfig(compaction.retryConfig()).build());

            JsonNode body = endpoint.next();
            assertEquals("minimal", body.path("reasoning_effort").asText(),
                    "摘要声明的强度必须落到线上，而不是又回到不思考");
            assertEquals(32768, body.path("max_tokens").asInt());
        }
    }

    @Test
    void anAnthropicSummaryThinksAtTheStrengthItWasGiven() throws Exception {
        try (Endpoint endpoint = new Endpoint(); HttpClient client = HttpClient.newHttpClient()) {
            TextModelConfig main = connection(endpoint, "claude-sonnet-4-5", ModelProtocol.ANTHROPIC)
                    .toBuilder().baseUrl(endpoint.baseUrl() + "/messages")
                    .reuseModelForCompaction(false)
                    .compactModel(new CompactModelConfig(endpoint.baseUrl() + "/messages", "test-key",
                            "claude-sonnet-4-5", null, null, "high"))
                    .build();
            ModelGateway gateway = DefaultModelGateway.withBuiltInBindings(
                    List.of(new ModelProviderConfig().anthropicChatModelProvider(client)));
            RequestCompactModelResolver.CompactionModel compaction =
                    new RequestCompactModelResolver((id, version) -> main).resolve(AgentRequest.builder()
                            .modelConfigSpec(SensitiveDataSpec.builder().id(1L).version(1).build()).build());

            gateway.invoke(compaction.config(), ModelChatCommand.class,
                    () -> ModelChatCommand.builder().chatRequest(request)
                            .retryConfig(compaction.retryConfig()).build());

            JsonNode body = endpoint.next();
            assertEquals("enabled", body.path("thinking").path("type").asText(),
                    "声明了强度就不能再钉成 disabled");
            assertEquals(8192, body.path("thinking").path("budget_tokens").asInt());
        }
    }

    private TextModelConfig connection(Endpoint endpoint, String model, ModelProtocol protocol) {
        return TextModelConfig.builder().protocol(protocol).baseUrl(endpoint.baseUrl())
                .apiKey("test-key").modelName(model).timeout(Duration.ofSeconds(5))
                .reasoningEffort("high").maxTokens(5000)
                .sendThinking(true).returnThinking(true).build();
    }

    private static final class Endpoint implements AutoCloseable {
        private final HttpServer server;
        private final LinkedBlockingQueue<JsonNode> requests = new LinkedBlockingQueue<>();

        private Endpoint() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody());
                requests.add(body);
                String response = exchange.getRequestURI().getPath().endsWith("/messages") ? """
                        {"id":"summary","type":"message","role":"assistant","model":"claude-sonnet-4-6",
                        "content":[{"type":"text","text":"summary"}],"stop_reason":"end_turn",
                        "usage":{"input_tokens":10,"output_tokens":2}}
                        """ : """
                        {"id":"summary","model":"gpt-test","choices":[{"index":0,
                        "message":{"role":"assistant","content":"summary","reasoning_content":"internal"},"finish_reason":"stop"}],
                        "usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12,
                        "prompt_tokens_details":{"cached_tokens":6,"audio_tokens":0,"other_detail":1}}}
                        """;
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        private String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1"; }

        private JsonNode next() throws InterruptedException {
            JsonNode body = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(body);
            return body;
        }

        public void close() { server.stop(0); }
    }
}
