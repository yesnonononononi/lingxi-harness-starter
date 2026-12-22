package com.summit.harness.net.transport;

import com.summit.harness.net.anthropic.AnthropicChatModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.image.ImageGenerationOptions;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import com.summit.harness.net.openai.DefaultChatModel;
import com.summit.harness.net.openai.MessageSerializer;
import com.summit.harness.net.openai.ModelChatResolver;
import com.summit.harness.net.openai.RequestBodyFactory;
import com.summit.harness.net.openai.ResponseSerializer;
import com.summit.harness.net.openai.audio.DefaultAudioModel;
import com.summit.harness.net.openai.image.DefaultImageModel;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ModelHttpHeadersWireTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @Test
    void openAiChatMergesStaticAndDynamicHeadersPerRequest() throws Exception {
        AtomicReference<Headers> captured = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            captured.set(exchange.getRequestHeaders());
            byte[] resp = """
                    {"id":"cmpl-1","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (var out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.start();
        try {
            TextModelConfig config = TextModelConfig.builder()
                    .protocol(ModelProtocol.OPENAI)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions")
                    .apiKey("k-1")
                    .modelName("gpt-test")
                    .headers(Map.of("X-App", "lingxi", "command-session-id", "static-val"))
                    .build();
            ModelChatResolver resolver = new ModelChatResolver(
                    new RequestBodyFactory(new MessageSerializer(mapper), mapper), mapper, new ResponseSerializer());
            DefaultChatModel model = new DefaultChatModel(config, resolver, httpClient);

            model.chat(ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("hi")))
                    .headers(Map.of("Command-Session-id", "sess-99", "X-Exec", "exec-1"))
                    .build());

            Headers headers = captured.get();
            assertNotNull(headers);
            assertEquals("lingxi", headers.getFirst("X-App"));
            assertEquals("sess-99", headers.getFirst("Command-Session-id"));
            assertEquals("exec-1", headers.getFirst("X-Exec"));
            assertEquals("application/json", headers.getFirst("Content-Type"));
            assertEquals("Bearer k-1", headers.getFirst("Authorization"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anthropicChatMergesStaticAndDynamicHeadersPerRequest() throws Exception {
        AtomicReference<Headers> captured = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            captured.set(exchange.getRequestHeaders());
            byte[] resp = """
                    {"id":"msg-1","type":"message","role":"assistant","content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (var out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.start();
        try {
            TextModelConfig config = TextModelConfig.builder()
                    .protocol(ModelProtocol.ANTHROPIC)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/messages")
                    .apiKey("ak-1")
                    .modelName("claude-test")
                    .headers(Map.of("X-App", "lingxi", "anthropic-beta", "prompt-caching-2024-07-31"))
                    .build();
            AnthropicChatModel model = new AnthropicChatModel(config, httpClient, mapper);

            model.chat(ChatRequestEntity.builder()
                    .messages(List.of(UserMessageEntity.from("hi")))
                    .headers(Map.of("Command-Session-id", "sess-anthropic"))
                    .build());

            Headers headers = captured.get();
            assertNotNull(headers);
            assertEquals("lingxi", headers.getFirst("X-App"));
            assertEquals("prompt-caching-2024-07-31", headers.getFirst("anthropic-beta"));
            assertEquals("sess-anthropic", headers.getFirst("Command-Session-id"));
            assertEquals("application/json", headers.getFirst("Content-Type"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void imageAndAudioModelsForwardStaticAndDynamicHeaders() throws Exception {
        AtomicReference<Headers> imageHeaders = new AtomicReference<>();
        AtomicReference<Headers> audioHeaders = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/images/generations", exchange -> {
            imageHeaders.set(exchange.getRequestHeaders());
            byte[] resp = """
                    {"data":[{"b64_json":"aW1hZ2U="}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (var out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.createContext("/v1/audio/speech", exchange -> {
            audioHeaders.set(exchange.getRequestHeaders());
            byte[] resp = "audio-bytes".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
            exchange.sendResponseHeaders(200, resp.length);
            try (var out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.start();
        try {
            VisionModelConfig imageConfig = VisionModelConfig.builder()
                    .protocol(ModelProtocol.OPENAI)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/images/generations")
                    .apiKey("ik-1")
                    .modelName("img-test")
                    .headers(Map.of("X-Static", "img"))
                    .build();
            new DefaultImageModel(httpClient, mapper, imageConfig)
                    .generate("a cat", ImageGenerationOptions.EMPTY, Map.of("Command-Session-id", "sess-img"));

            assertEquals("img", imageHeaders.get().getFirst("X-Static"));
            assertEquals("sess-img", imageHeaders.get().getFirst("Command-Session-id"));

            AudioModelConfig audioConfig = AudioModelConfig.builder()
                    .protocol(ModelProtocol.OPENAI)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/audio/speech")
                    .apiKey("sk-1")
                    .modelName("tts-test")
                    .headers(Map.of("X-Static", "audio"))
                    .build();
            new DefaultAudioModel(httpClient, mapper, audioConfig)
                    .speech("hello", AudioGenerationOptions.EMPTY, Map.of("Command-Session-id", "sess-audio"));

            assertEquals("audio", audioHeaders.get().getFirst("X-Static"));
            assertEquals("sess-audio", audioHeaders.get().getFirst("Command-Session-id"));
        } finally {
            server.stop(0);
        }
    }
}
