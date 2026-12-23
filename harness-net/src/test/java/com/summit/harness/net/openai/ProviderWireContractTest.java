package com.summit.harness.net.openai;

import com.summit.harness.net.anthropic.AnthropicChatModel;
import java.net.http.HttpClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.AnthropicOptions;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import com.summit.core.model.streaming.StreamingHandler;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Witnesses model request serialization and response parsing through a local HTTP endpoint. */
class ProviderWireContractTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openAiReportsTransportIoAsRetryable(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint(true)) {
            TextModelConfig config = config(endpoint, "gpt-test", CHAT).build();
            List<Message> messages = List.of(UserMessageEntity.from("question"));
            Throwable failure = streaming
                    ? assertThrows(ExecutionException.class, () -> call(endpoint, config, true, messages, false)).getCause()
                    : assertThrows(RetriableModelException.class, () -> call(endpoint, config, false, messages, false));
            assertInstanceOf(RetriableModelException.class, failure);
            assertInstanceOf(IOException.class, failure.getCause());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicEffortAndSignedThinkingSurviveTwoModelRounds(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).reasoningEffort("high").build();
            ChatResponseEntity first = call(endpoint, config, streaming, List.of(UserMessageEntity.from("question")), true);
            JsonNode firstRequest = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(firstRequest);
            assertEquals("adaptive", firstRequest.path("thinking").path("type").asText());
            assertFalse(firstRequest.path("thinking").has("budget_tokens"));
            assertEquals("high", firstRequest.path("output_config").path("effort").asText());
            assertFalse(firstRequest.has("reasoning_effort"));
            assertEquals(streaming, firstRequest.path("stream").asBoolean());
            assertEquals("reason", first.getAiMessageEntity().getThinking());
            JsonNode nativeContent = new ObjectMapper().valueToTree(first.getAiMessageEntity().getAttributes()
                    .get(com.summit.harness.net.anthropic.ResponseSerializer.NATIVE_CONTENT_ATTRIBUTE));
            assertEquals("signed", nativeContent.at("/blocks/0/signature").asText(), nativeContent.toString());
            assertEquals("opaque", nativeContent.at("/blocks/1/data").asText(), nativeContent.toString());
            assertEquals(210, first.getTokenUsage().getTotalTokens());
            assertEquals(180, first.getTokenUsage().getInputTokens().getInputTokens());
            assertEquals(60, first.getTokenUsage().getInputTokens().getCacheHitTokens());
            assertEquals("call-1", first.getAiMessageEntity().getToolCalls().getFirst().id());
            call(endpoint, config, streaming, List.of(UserMessageEntity.from("question"), first.getAiMessageEntity(),
                    ToolMessageEntity.builder().id("call-1").name("lookup").toolOutput("result").build()), true);
            JsonNode next = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(next);
            JsonNode content = next.path("messages").get(1).path("content");
            assertEquals("thinking", content.get(0).path("type").asText());
            assertEquals("signed", content.get(0).path("signature").asText());
            assertEquals("redacted_thinking", content.get(1).path("type").asText());
            assertEquals("opaque", content.get(1).path("data").asText());
            assertEquals("tool_use", content.get(2).path("type").asText());
            assertEquals("call-1", next.path("messages").get(2).path("content").get(0).path("tool_use_id").asText());
            assertEquals("result", next.path("messages").get(2).path("content").get(0).path("content").asText());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openAiKeepsItsNativeReasoningEffort(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "gpt-test", CHAT).reasoningEffort("xhigh").build(), streaming,
                    List.of(UserMessageEntity.from("question")), false);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("xhigh", request.path("reasoning_effort").asText());
            assertFalse(request.has("thinking"));
            assertFalse(request.has("output_config"));
        }
    }

    /**
     * A strength no preset names is the caller's own: an OpenAI-compatible endpoint takes it
     * verbatim, and the framework neither rewrites nor drops it.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openAiPassesACustomReasoningStrengthVerbatim(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "gpt-test", CHAT).reasoningEffort("ultra").build(), streaming,
                    List.of(UserMessageEntity.from("question")), false);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("ultra", request.path("reasoning_effort").asText());
        }
    }

    /**
     * An adaptive Claude takes effort as a parameter, so a custom strength reaches it verbatim while
     * the thinking type stays the adaptive one the model generation implies.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicAdaptivePassesACustomReasoningStrengthVerbatim(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "claude-sonnet-4-6", MESSAGES).reasoningEffort("ultra").build(), streaming,
                    List.of(UserMessageEntity.from("question")), true);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("adaptive", request.path("thinking").path("type").asText());
            assertFalse(request.path("thinking").has("budget_tokens"));
            assertEquals("ultra", request.path("output_config").path("effort").asText());
        }
    }

    /**
     * A manual-thinking Claude derives its budget from a preset, so a custom strength is refused
     * instead of being sent without the budget it would need.
     */
    @Test
    void anthropicManualThinkingRefusesACustomReasoningStrength() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-5", MESSAGES).reasoningEffort("ultra").build();
            ChatRequestEntity request = ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("question"))).build();

            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> endpoint.anthropic(config).chat(request));

            assertTrue(failure.getMessage().contains("ultra"), failure.getMessage());
        }
    }

    @Test
    void openAiBodyStaysStandardWhateverTheProviderName() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "deepseek-reasoner", CHAT).build(), false,
                    List.of(UserMessageEntity.from("question")), false);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertFalse(request.has("thinking"), "the OpenAI body carries no provider-specific field");
        }
    }

    /** Complete endpoints: a configuration names the URL it is requested at, and this fixture serves both wire shapes. */
    private static final String CHAT = "/v1/chat/completions";
    private static final String MESSAGES = "/v1/messages";

    private TextModelConfig.TextModelConfigBuilder<?, ?> config(Endpoint endpoint, String model, String path) {
        return TextModelConfig.builder().baseUrl(endpoint.endpoint(path)).apiKey("test-key").modelName(model)
                .timeout(Duration.ofSeconds(10)).maxTokens(4096).sendThinking(true).returnThinking(true);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void manualThinkingUsesBudgetBelowTheOutputLimit(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "claude-sonnet-4-5", MESSAGES).reasoningEffort("low").build(), streaming,
                    List.of(UserMessageEntity.from("question")), true);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("enabled", request.path("thinking").path("type").asText());
            assertEquals(1024, request.path("thinking").path("budget_tokens").asInt());
            assertEquals(4096, request.path("max_tokens").asInt());
            assertFalse(request.has("output_config"));
        }
    }

    /**
     * A level whose budget cannot stay below the output limit is refused instead of being silently
     * shrunk: what reaches Anthropic must be the budget the level asked for, and
     * {@code ReasoningEffortPlan.invalidReason} refuses the same pair before any conversation starts.
     */
    @Test
    void manualThinkingRefusesABudgetItCannotKeepBelowTheOutputLimit() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-5", MESSAGES).reasoningEffort("high").build();
            ChatRequestEntity request = ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("question"))).build();

            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> endpoint.anthropic(config).chat(request));

            assertTrue(failure.getMessage().contains("8192"), failure.getMessage());
        }
    }

    /**
     * A name the framework cannot classify gets neither the adaptive thinking type nor the native
     * effort: an endpoint may serve anything under any name, and an unknown parameter is a 400 the
     * invoker will not retry.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicSendsNoThinkingForAModelNameItCannotClassify(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            call(endpoint, config(endpoint, "deepseek/deepseek-v4.1-flash", MESSAGES).reasoningEffort("high").build(),
                    streaming, List.of(UserMessageEntity.from("question")), true);
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertFalse(request.has("thinking"), "an unreadable model name must not gamble on the newer protocol");
            assertFalse(request.has("output_config"), "an unreadable model name must not gamble on output_config");
        }
    }

    @Test
    void compactProviderUsesNativeAnthropicWithThinkingDisabled() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            endpoint.anthropic(config(endpoint, "claude-sonnet-4-6", MESSAGES)
                    .reasoningEffort("none").build()).chat(ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("summarize"))).build());
            JsonNode request = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(request);
            assertEquals("disabled", request.path("thinking").path("type").asText());
            assertFalse(request.has("output_config"));
        }
    }

    @Test
    void openAiCompactionOmitsUnspecifiedReasoningEffortAndRetainsExplicitValues() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "gpt-test", CHAT).sendThinking(false).returnThinking(false).build();
            ChatRequestEntity request = ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("summarize"))).build();
            endpoint.openAi(config).chat(request);
            JsonNode omitted = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(omitted);
            assertFalse(omitted.has("reasoning_effort"));

            endpoint.openAi(config.toBuilder().reasoningEffort("low").build()).chat(request);
            JsonNode explicit = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(explicit);
            assertEquals("low", explicit.path("reasoning_effort").asText());
        }
    }

    /**
     * Anthropic reports zero cache reads unless the request marks the reusable prefix with
     * {@code cache_control}; the flag has to reach the wire, not just sit in the config.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicMarksReusablePrefixOnlyWhenPromptCacheEnabled(boolean enabled) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).anthropicOptions(AnthropicOptions.builder().promptCache(enabled).build()).build();
            ToolDefinition<?> lookup = ToolDefinition.builder()
                    .id("lookup").name("lookup").description("Lookup something")
                    .maxOutput(100).timeout(5L)
                    .executor(execution -> ToolExecuteResult.success("ok"))
                    .build();
            ChatRequestEntity request = ChatRequestEntity.builder()
                    .messages(List.of(SystemMessageEntity.builder().text("system prompt").build(),
                            UserMessageEntity.from("question")))
                    .tools(List.of(lookup))
                    .build();
            endpoint.anthropic(config).chat(request);

            JsonNode body = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(body);
            String systemCache = body.path("system").get(0).path("cache_control").path("type").asText("");
            String toolCache = body.path("tools").get(0).path("cache_control").path("type").asText("");
            assertEquals(enabled, "ephemeral".equals(systemCache), "system prompt cache marker");
            assertEquals(enabled, "ephemeral".equals(toolCache), "tool definitions cache marker");
        }
    }

    /**
     * Automatic conversation caching is a top-level {@code cache_control} and its TTL rides inside it,
     * so neither may reach Anthropic while the flag is off.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicSendsAutomaticCacheControlOnlyWhenConversationCachingEnabled(boolean enabled) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES)
                    .anthropicOptions(AnthropicOptions.builder()
                            .promptCacheConversation(enabled).promptCacheTtl("1h").build()).build();
            call(endpoint, config, false, List.of(UserMessageEntity.from("question")), true);

            JsonNode body = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(body);
            JsonNode cacheControl = body.path("cache_control");
            assertEquals(enabled, "ephemeral".equals(cacheControl.path("type").asText("")),
                    "automatic conversation cache marker");
            assertEquals(enabled, "1h".equals(cacheControl.path("ttl").asText("")), "cache TTL");
        }
    }

    /**
     * A thinking block is signed against the request that produced it. When the tool list changed
     * between rounds — an MCP server publishing more tools is enough — replaying the block is a 400
     * the invoker never retries, so the block goes and the turn stays.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicDropsThinkingBoundToAnotherToolList(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).reasoningEffort("high").build();
            ToolDefinition<?> lookup = definition("lookup");
            ChatRequestEntity firstRequest = ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("question"))).tools(List.of(lookup)).build();
            ChatResponseEntity first = call(endpoint, config, streaming, firstRequest, true);
            assertNotNull(endpoint.requests.poll(10, TimeUnit.SECONDS));

            ChatRequestEntity second = ChatRequestEntity.builder()
                    .tools(List.of(lookup, definition("another")))
                    .messages(List.of(UserMessageEntity.from("question"), first.getAiMessageEntity(),
                            ToolMessageEntity.builder().id("call-1").name("lookup").toolOutput("result").build()))
                    .build();
            call(endpoint, config, streaming, second, true);

            JsonNode replay = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(replay);
            JsonNode content = replay.path("messages").get(1).path("content");
            assertEquals(1, content.size(), "only the tool_use block may survive: " + content);
            assertEquals("tool_use", content.get(0).path("type").asText());
            assertEquals("call-1", content.get(0).path("id").asText());
        }
    }

    /**
     * The mirror image of dropping: while the tool list is unchanged the signed block still belongs
     * to the request and has to be replayed, or the model loses the reasoning it is continuing.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anthropicKeepsThinkingWhileTheToolListIsUnchanged(boolean streaming) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).reasoningEffort("high").build();
            ToolDefinition<?> lookup = definition("lookup");
            ChatResponseEntity first = call(endpoint, config, streaming, ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("question"))).tools(List.of(lookup)).build(), true);
            assertNotNull(endpoint.requests.poll(10, TimeUnit.SECONDS));

            call(endpoint, config, streaming, ChatRequestEntity.builder()
                    .tools(List.of(lookup))
                    .messages(List.of(UserMessageEntity.from("question"), first.getAiMessageEntity(),
                            ToolMessageEntity.builder().id("call-1").name("lookup").toolOutput("result").build()))
                    .build(), true);

            JsonNode replay = endpoint.requests.poll(10, TimeUnit.SECONDS);
            assertNotNull(replay);
            JsonNode content = replay.path("messages").get(1).path("content");
            assertEquals("thinking", content.get(0).path("type").asText(), content.toString());
            assertEquals("signed", content.get(0).path("signature").asText(), content.toString());
            assertEquals("redacted_thinking", content.get(1).path("type").asText(), content.toString());
        }
    }

    @Test
    void anthropicStreamWithoutMessageStopStaysRetryable() throws Exception {
        String body = "event: message_start\n"
                + "data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg-1\",\"type\":\"message\","
                + "\"role\":\"assistant\",\"model\":\"claude-sonnet-4-6\",\"content\":[]}}\n\n";
        try (Endpoint endpoint = new Endpoint(body)) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).build();
            Throwable failure = assertThrows(ExecutionException.class,
                    () -> call(endpoint, config, true, List.of(UserMessageEntity.from("question")), true)).getCause();
            assertInstanceOf(RetriableModelException.class, failure);
            assertTrue(failure.getMessage().contains("message_stop"), failure.getMessage());
        }
    }

    @Test
    void anthropicStreamEndingWithoutTrailingBlankLineIsStillDelivered() throws Exception {
        String complete = Endpoint.anthropicStream();
        String body = complete.substring(0, complete.length() - 2);
        try (Endpoint endpoint = new Endpoint(body)) {
            TextModelConfig config = config(endpoint, "claude-sonnet-4-6", MESSAGES).reasoningEffort("high").build();
            ChatResponseEntity response = call(endpoint, config, true, List.of(UserMessageEntity.from("question")), true);
            assertEquals("reason", response.getAiMessageEntity().getThinking());
        }
    }

    @Test
    void openAiStreamEndingAfterFinishReasonStillCompletes() throws Exception {
        String body = "data: {\"id\":\"msg-1\",\"model\":\"gpt-test\","
                + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"answer\"}}]}\n\n"
                + "data: {\"id\":\"msg-1\",\"model\":\"gpt-test\","
                + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
        try (Endpoint endpoint = new Endpoint(body)) {
            TextModelConfig config = config(endpoint, "gpt-test", CHAT).build();
            ChatResponseEntity response = call(endpoint, config, true, List.of(UserMessageEntity.from("question")), false);
            assertEquals("answer", response.getAiMessageEntity().getText());
        }
    }

    private static ToolDefinition<?> definition(String name) {
        return ToolDefinition.builder()
                .id(name).name(name).description("Tool " + name)
                .maxOutput(100).timeout(5L)
                .executor(execution -> ToolExecuteResult.success("ok"))
                .build();
    }

    private ChatResponseEntity call(Endpoint endpoint, TextModelConfig config, boolean streaming, List<Message> messages,
                                    boolean anthropic) throws Exception {
        return call(endpoint, config, streaming, ChatRequestEntity.builder().messages(messages).build(), anthropic);
    }

    private ChatResponseEntity call(Endpoint endpoint, TextModelConfig config, boolean streaming, ChatRequestEntity request,
                                    boolean anthropic) throws Exception {
        if (!streaming) {
            com.summit.core.model.chat.ChatModel model = anthropic ? endpoint.anthropic(config) : endpoint.openAi(config);
            return model.chat(request);
        }
        CompletableFuture<ChatResponseEntity> completed = new CompletableFuture<>();
        com.summit.core.model.chat.ChatModel streamingModel = anthropic ? endpoint.anthropic(config) : endpoint.openAi(config);
        streamingModel.chat(request, new StreamingChatResponseHandler() {
            public void onPartialResponse(String text, StreamingHandler handle) {}
            public void onPartialThinking(String text, StreamingHandler handle) {}
            public void onFinalResponse(ChatResponseEntity response) { completed.complete(response); }
            public void onError(Throwable error) { completed.completeExceptionally(error); }
        });
        return completed.get(10, TimeUnit.SECONDS);
    }

    private static final class Endpoint implements AutoCloseable {
        private final HttpServer server;
        private final HttpClient client = HttpClient.newHttpClient();
        private final ObjectMapper mapper = new ObjectMapper();

        private AnthropicChatModel anthropic(TextModelConfig config) {
            return new AnthropicChatModel(config, client, mapper);
        }

        private DefaultChatModel openAi(TextModelConfig config) {
            var resolver = new ModelChatResolver(new RequestBodyFactory(new MessageSerializer(mapper), mapper),
                    mapper, new ResponseSerializer());
            return new DefaultChatModel(config, resolver, client);
        }
        private final LinkedBlockingQueue<JsonNode> requests = new LinkedBlockingQueue<>();
        private Endpoint() throws Exception {
            this(false);
        }

        private Endpoint(boolean truncate) throws Exception {
            this(truncate, null);
        }

        /** Serves the given SSE body for streaming requests instead of the canned provider streams. */
        private Endpoint(String streamingBody) throws Exception {
            this(false, streamingBody);
        }

        private Endpoint(boolean truncate, String streamingBody) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/", exchange -> {
                try (exchange) {
                    JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody());
                    requests.add(body);
                    boolean streaming = body.path("stream").asBoolean();
                    boolean anthropic = exchange.getRequestURI().getPath().endsWith("messages");
                    String response = streamingBody != null && streaming ? streamingBody
                            : anthropic ? (streaming ? anthropicStream() : anthropicResponse())
                            : (streaming ? openAiStream() : openAiResponse());
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", streaming ? "text/event-stream" : "application/json");
                    exchange.sendResponseHeaders(200, truncate ? bytes.length + 1 : bytes.length);
                    exchange.getResponseBody().write(bytes, 0, truncate ? 5 : bytes.length);
                }
            });
            server.start();
        }
        private String endpoint(String path) { return "http://127.0.0.1:" + server.getAddress().getPort() + path; }
        public void close() { server.stop(0); client.close(); }

        private static String anthropicResponse() {
            return """
                    {"id":"msg-1","type":"message","role":"assistant","model":"claude-sonnet-4-6",
                    "content":[{"type":"thinking","thinking":"reason","signature":"signed"},
                    {"type":"redacted_thinking","data":"opaque"},
                    {"type":"tool_use","id":"call-1","name":"lookup","input":{}}],
                    "stop_reason":"tool_use","usage":{"input_tokens":100,"output_tokens":30,
                    "cache_creation_input_tokens":20,"cache_read_input_tokens":60}}
                    """;
        }
        private static String anthropicStream() {
            return event("message_start", """
                    {"type":"message_start","message":{"id":"msg-1","type":"message","role":"assistant",
                    "model":"claude-sonnet-4-6","content":[],"usage":{"input_tokens":100,"output_tokens":0,
                    "cache_creation_input_tokens":20,"cache_read_input_tokens":60}}}
                    """) + event("content_block_start", """
                    {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}
                    """) + event("content_block_delta", """
                    {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"reason"}}
                    """) + event("content_block_delta", """
                    {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"signed"}}
                    """) + event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}")
                    + event("content_block_start", """
                    {"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"opaque"}}
                    """) + event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":1}")
                    + event("content_block_start", """
                    {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"call-1","name":"lookup","input":{}}}
                    """) + event("content_block_delta", """
                    {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{}"}}
                    """) + event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":2}")
                    + event("message_delta", """
                    {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":30}}
                    """) + event("message_stop", "{\"type\":\"message_stop\"}");
        }
        private static String event(String name, String json) {
            return "event: " + name + "\ndata: " + json.strip().replace("\n", "") + "\n\n";
        }
        private static String openAiResponse() {
            return """
                    {"id":"msg-1","model":"gpt-test","choices":[{"index":0,"message":{"role":"assistant","content":"answer"},"finish_reason":"stop"}]}
                    """;
        }
        private static String openAiStream() {
            return event("", """
                    {"id":"msg-1","model":"gpt-test","choices":[{"index":0,"delta":{"role":"assistant","content":"answer"}}]}
                    """) + event("", """
                    {"id":"msg-1","model":"gpt-test","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}
                    """) + "data: [DONE]\n\n";
        }
    }
}
