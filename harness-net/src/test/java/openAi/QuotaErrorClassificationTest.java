package openAi;

import anthropic.AnthropicChatModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.ModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingChatModel;
import com.summit.core.model.streaming.StreamingChatResponseHandler;
import com.summit.core.model.streaming.StreamingHandler;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 429 has two very different meanings and only the provider's error code separates them.
 *
 * <p>A rate limit is transient and worth a retry. An exhausted quota is terminal: the account cannot
 * pay for the request, so a retry costs money and cannot succeed. Both arrive as 429, which is why
 * the retired {@code ProviderErrorMapper} classified by code rather than status and why this
 * implementation has to do the same.</p>
 */
class QuotaErrorClassificationTest {

    /** Complete endpoints: a configuration names the URL it is requested at. */
    private static final String CHAT = "/v1/chat/completions";
    private static final String MESSAGES = "/v1/messages";

    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<String> body = new AtomicReference<>("");
    private final AtomicInteger status = new AtomicInteger(429);
    private final AtomicInteger requests = new AtomicInteger();

    private HttpServer server;
    private HttpClient client;
    private String baseUrl;
    /** Appended verbatim to the endpoint, so a query string reaches the request as configured. */
    private String query = "";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        client = HttpClient.newHttpClient();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        query = "";
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        client.close();
    }

    @Test
    void openAiQuotaExhaustionIsTerminal() {
        body.set("{\"error\":{\"message\":\"You exceeded your current quota\","
                + "\"type\":\"insufficient_quota\",\"code\":\"insufficient_quota\"}}");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::openAiCall);

        assertTrue(failure.getMessage().contains("insufficient_quota"), failure.getMessage());
        assertTrue(failure.getMessage().contains("HTTP 429"), failure.getMessage());
        assertEquals(1, requests.get(), "a terminal quota error must not be retried");
    }

    @Test
    void openAiBillingCodeIsTerminalEvenWithoutTheQuotaType() {
        body.set("{\"error\":{\"message\":\"Billing hard limit has been reached\","
                + "\"type\":\"invalid_request_error\",\"code\":\"billing_hard_limit_reached\"}}");

        assertThrows(NonRetriableModelException.class, this::openAiCall);
    }

    @Test
    void openAiRateLimitStaysRetriable() {
        body.set("{\"error\":{\"message\":\"Rate limit reached for gpt-test\","
                + "\"type\":\"rate_limit_error\",\"code\":\"rate_limit_exceeded\"}}");

        assertThrows(RetriableModelException.class, this::openAiCall);
    }

    @Test
    void anUnparseable429BodyStaysRetriable() {
        body.set("upstream proxy says slow down");

        assertThrows(RetriableModelException.class, this::openAiCall);
    }

    @Test
    void anthropicBillingCodeIsTerminal() {
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"billing_error\","
                + "\"message\":\"Your credit balance is too low\"}}");

        assertThrows(NonRetriableModelException.class, this::anthropicCall);
    }

    /**
     * The rejected request body is never repeatable evidence — the conversation moves on — so a bare
     * status code leaves nothing to diagnose. The provider's own type and message must survive.
     */
    @Test
    void anthropicKeepsTheProviderErrorTypeAndMessage() {
        status.set(400);
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":"
                + "\"max_tokens: 102400 > 64000, which is the maximum allowed number of output tokens\"}}");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::anthropicCall);

        assertTrue(failure.getMessage().contains("HTTP 400"), failure.getMessage());
        assertTrue(failure.getMessage().contains("invalid_request_error"), failure.getMessage());
        assertTrue(failure.getMessage().contains("max_tokens: 102400"), failure.getMessage());
    }

    /** The streaming path is the one that actually reaches a 400 first — it must keep the text too. */
    @Test
    void streamingAnthropicFailureKeepsTheProviderText() throws Exception {
        status.set(400);
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                + "\"message\":\"thinking.type: adaptive is not supported\"}}");

        Throwable failure = assertThrows(ExecutionException.class, this::anthropicStreamingCall).getCause();

        assertInstanceOf(NonRetriableModelException.class, failure);
        assertTrue(failure.getMessage().contains("invalid_request_error"), failure.getMessage());
        assertTrue(failure.getMessage().contains("adaptive is not supported"), failure.getMessage());
        assertTrue(failure.getMessage().contains("model=claude-sonnet-4-6"), failure.getMessage());
        assertTrue(failure.getMessage().contains("endpoint=" + baseUrl + MESSAGES), failure.getMessage());
    }

    @Test
    void anthropicKeepsABodyThatIsNotAnErrorDocument() {
        status.set(502);
        body.set("<html>upstream gateway unavailable</html>");

        RetriableModelException failure = assertThrows(RetriableModelException.class, this::anthropicCall);

        assertTrue(failure.getMessage().contains("HTTP 502"), failure.getMessage());
        assertTrue(failure.getMessage().contains("upstream gateway unavailable"), failure.getMessage());
    }

    /** A rejected request body is explained once; the log line keeps as much of it as it wants. */
    @Test
    void anthropicKeepsAnEndlessErrorDetailWhole() {
        status.set(400);
        String detail = "x".repeat(2000);
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\""
                + detail + "\"}}");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::anthropicCall);

        assertTrue(failure.getMessage().endsWith(detail), "the provider's text is reported whole, never trimmed here");
        assertTrue(failure.getMessage().startsWith("Anthropic request failed with HTTP 400 [model=claude-sonnet-4-6, endpoint="),
                failure.getMessage());
    }

    @Test
    void anthropicReportsTheStatusAloneWhenThereIsNoBody() {
        status.set(400);
        body.set("");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::anthropicCall);

        assertEquals("Anthropic request failed with HTTP 400 [model=claude-sonnet-4-6, endpoint="
                + baseUrl + MESSAGES + "]", failure.getMessage());
    }

    /**
     * A refusal such as {@code permission_error: the provider refused this request} names neither the
     * model nor the endpoint that refused it, which is the first thing anyone asks when one machine
     * talks to a relay and the API. The message has to answer it without the request body to hand.
     */
    @Test
    void anthropicRefusalNamesTheModelAndEndpointItCalled() {
        status.set(403);
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"permission_error\","
                + "\"message\":\"The provider refused this request. The refused request wasn't charged.\"}}");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::anthropicCall);

        assertEquals("Anthropic request failed with HTTP 403 [model=claude-sonnet-4-6, endpoint="
                        + baseUrl + MESSAGES + "]: permission_error: The provider refused this request. "
                        + "The refused request wasn't charged.", failure.getMessage());
    }

    /** The endpoint travels in the message, never the query: a relay may put its credential there. */
    @Test
    void anthropicNeverEchoesTheQueryString() {
        query = "?api_key=secret";
        status.set(403);
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"permission_error\",\"message\":\"refused\"}}");

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class, this::anthropicCall);

        assertTrue(failure.getMessage().contains("endpoint=http://127.0.0.1:"), failure.getMessage());
        assertFalse(failure.getMessage().contains("secret"), failure.getMessage());
    }

    @Test
    void anthropicRateLimitStaysRetriable() {
        body.set("{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\","
                + "\"message\":\"Number of requests exceeded your rate limit\"}}");

        assertThrows(RetriableModelException.class, this::anthropicCall);
    }

    private void openAiCall() {
        ModelChatResolver resolver = new ModelChatResolver(
                new RequestBodyFactory(new MessageSerializer(json), json), json, new ResponseSerializer());
        ChatModel model = new DefaultChatModel(config("gpt-test"), resolver, client);
        model.chat(request());
    }

    private void anthropicCall() {
        ChatModel model = new AnthropicChatModel(config("claude-sonnet-4-6"), client, json);
        model.chat(request());
    }

    private void anthropicStreamingCall() throws Exception {
        StreamingChatModel model = new AnthropicChatModel(config("claude-sonnet-4-6"), client, json);
        CompletableFuture<ChatResponseEntity> completed = new CompletableFuture<>();
        model.chat(request(), new StreamingChatResponseHandler() {
            public void onPartialResponse(String text, StreamingHandler handle) {}
            public void onPartialThinking(String text, StreamingHandler handle) {}
            public void onFinalResponse(ChatResponseEntity response) { completed.complete(response); }
            public void onError(Throwable error) { completed.completeExceptionally(error); }
        });
        completed.get(10, TimeUnit.SECONDS);
    }

    private static ChatRequestEntity request() {
        return ChatRequestEntity.builder().messages(List.of(UserMessageEntity.from("question"))).build();
    }

    private String endpoint(String path) { return baseUrl + path + query; }

    private ModelConfig config(String modelName) {
        String path = modelName.startsWith("claude") ? MESSAGES : CHAT;
        return ModelConfig.builder().protocol(modelName.startsWith("claude") ? ModelProtocol.ANTHROPIC : ModelProtocol.OPENAI).baseUrl(endpoint(path)).apiKey("test-key")
                .modelName(modelName).timeout(Duration.ofSeconds(10)).maxTokens(4096).build();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
