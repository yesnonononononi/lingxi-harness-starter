package com.summit.harness.springbootautoconfigure.config;

import com.summit.core.agent.Image;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conf.ImageOptions;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.exception.NoSuchModelProviderException;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.ModelConfigProcessor;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.model.ModelInvoker;
import com.summit.core.model.ModelInvokerBinding;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.model.image.ImageModel;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.command.ImageCommand;
import com.summit.core.model.command.ImageEditCommand;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.command.TranscriptionCommand;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import com.summit.runtime.model.StreamingModelResponseBehaveDecider;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.summit.harness.net.openai.image.DefaultImageModel;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import com.summit.core.conversation.event.AgentEventPublisher;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelProviderRegistrationTest {
    @Test
    void imageConfigConnectsThroughTheRegistryToGenerationAndUsage() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> request = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/v1/images/generations", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = ("{\"created\":1,\"data\":[{\"b64_json\":\"aW1hZ2U=\"}],"
                    + "\"usage\":{\"input_tokens\":15,\"output_tokens\":80,\"total_tokens\":95,"
                    + "\"input_tokens_details\":{\"text_tokens\":5,\"image_tokens\":10},"
                    + "\"output_tokens_details\":{\"image_tokens\":80}}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(ModelProviderConfig.class, ModelConfiguration.class);
            context.refresh();
            VisionModelConfig config = VisionModelConfig.builder()
                    .protocol(ModelProtocol.OPENAI)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/images/generations")
                    .apiKey("openAi.image-key")
                    .modelName("openAi.image-test")
                    .timeout(Duration.ofSeconds(7))
                    .maxRetries(0)
                    .imageOptions(new ImageOptions("high", "1024x1024", 2))
                    .build();
            var model = assertInstanceOf(DefaultImageModel.class,
                    context.getBean("openAiImageModelProvider", ModelProvider.class).create(config));
            var result = model.generate("draw a tree");
            var body = new ObjectMapper().readTree(request.get());
            assertEquals("Bearer openAi.image-key", authorization.get());
            assertEquals("openAi.image-test", body.path("model").asText());
            assertEquals("high", body.path("quality").asText());
            assertEquals("1024x1024", body.path("size").asText());
            assertEquals(2, body.path("n").asInt());
            assertEquals("aW1hZ2U=", result.getMeta().getImages().getFirst().getBase64Data());
            assertEquals(95, result.getTokenUsage().getTotalTokens());
            assertEquals(80, result.getTokenUsage().getOutputTokens().getOutputTokens());
            assertEquals(80, result.getTokenUsage().getOutputTokens().getImageTokens());
            assertEquals(5, result.getTokenUsage().getInputTokens().getTextTokens());
            var overridden = context.getBean(ModelGateway.class).invoke(config, ImageCommand.class,
                    () -> ImageCommand.builder()
                            .responseId("openAi.image-response").prompt("wide tree")
                            .imageOptions(new ImageGenerationOptions("1536x1024", null, 1)).build());
            body = new ObjectMapper().readTree(request.get());
            assertEquals("openAi.image-response", overridden.getResponseId());
            assertEquals("Bearer openAi.image-key", authorization.get());
            assertEquals("openAi.image-test", body.path("model").asText());
            assertEquals("1536x1024", body.path("size").asText());
            assertEquals("high", body.path("quality").asText());
            assertEquals(1, body.path("n").asInt());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void netImageEditsSendMultipartOptionsAndClassifyTransientErrors() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<String> request = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> customHeader = new AtomicReference<>();
        server.createContext("/gateway/v1/images/edits", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            request.set(body);
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            customHeader.set(exchange.getRequestHeaders().getFirst("X-Route"));
            int attempt = attempts.incrementAndGet();
            int status = body.contains("invalid edit") ? 400 : attempt == 1 ? 503 : 200;
            String responseBody = body.contains("malformed response") ? "{" : body.contains("empty response") ? "{}"
                    : body.contains("unmasked edit") ? """
                    {"data":[{"b64_json":"aW1hZ2U=","url":"https://images.example/edited.webp"}]}
                    """ : """
                    {"data":[{"url":"https://images.example/edited.webp","revised_prompt":"polished"}],
                    "output_format":"webp"}
                    """;
            byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext(ModelProviderConfig.class)) {
            var model = assertInstanceOf(DefaultImageModel.class,
                    context.getBean("openAiImageModelProvider", ModelProvider.class).create(VisionModelConfig.builder()
                            .protocol(ModelProtocol.OPENAI)
                            .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/gateway/v1/images/edits")
                            .modelName("openAi.image-test").apiKey("local-test").maxRetries(1)
                            .headers(Map.of("X-Route", "images"))
                            .imageOptions(new ImageOptions("high", "1024x1024", 2))
                            .build()));
            Image source = Image.from("c291cmNl", "image/jpeg");
            Image mask = Image.from("bWFzaw==");
            var options = new ImageGenerationOptions("1536x1024", null, null, "transparent", "webp");
            assertThrows(RetriableModelException.class, () -> model.edit(source, mask, "polish", options));
            assertEquals(1, attempts.get());
            var response = model.edit(source, mask, "polish", options);
            assertEquals(2, attempts.get());
            assertEquals("images", customHeader.get());
            String boundary = contentType.get().substring("multipart/form-data; boundary=".length());
            assertTrue(request.get().endsWith("--" + boundary + "--\r\n"));
            assertTrue(request.get().contains("name=\"image\"; filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\nsource"));
            assertTrue(request.get().contains("name=\"mask\"; filename=\"mask.png\"\r\nContent-Type: image/png\r\n\r\nmask"));
            assertTrue(request.get().contains("name=\"quality\"\r\n\r\nhigh"));
            assertTrue(request.get().contains("name=\"size\"\r\n\r\n1536x1024"));
            assertTrue(request.get().contains("name=\"background\"\r\n\r\ntransparent"));
            assertTrue(request.get().contains("name=\"output_format\"\r\n\r\nwebp"));
            assertFalse(request.get().contains("name=\"n\""));
            var image = response.getAiMessageEntity().getImages().getFirst();
            assertSame(image, response.getMeta().getImages().getFirst());
            assertEquals("https://images.example/edited.webp", image.getUrl().toString());
            assertEquals("image/webp", image.mimeType());
            assertEquals("polished", image.getRevisedPrompt());

            var unmasked = model.edit(source, "unmasked edit\nkeep the frame \"as-is\"",
                    ImageGenerationOptions.builder().outputFormat("webp").build())
                    .getMeta().getImages().getFirst();
            assertFalse(request.get().contains("name=\"mask\""));
            assertTrue(request.get().contains("unmasked edit\nkeep the frame \"as-is\""));
            assertEquals("aW1hZ2U=", unmasked.getBase64Data());
            assertNull(unmasked.getUrl());
            assertNull(unmasked.getMimeType());
            assertFalse(model.toString().contains("local-test"));
            assertThrows(NonRetriableModelException.class, () -> model.edit(source, "invalid edit"));
            assertThrows(NonRetriableModelException.class, () -> model.edit(source, "malformed response"));
            assertThrows(NonRetriableModelException.class, () -> model.edit(source, "empty response"));
            assertThrows(NonRetriableModelException.class, () -> model.edit(Image.from("!"), "polish"));
            assertThrows(NonRetriableModelException.class, () -> model.generate(" "));
            assertThrows(UnsupportedOperationException.class,
                    () -> model.edit(source, "batch", new ImageGenerationOptions(null, null, 2)));
            assertEquals(6, attempts.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void registersOneProviderPerProtocolPerCapability() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(ModelProviderConfig.class);
            context.refresh();
            ModelGateway gateway = context.getBean(ModelGateway.class);
            // Chat is served over both protocols, and one route serves streaming and plain alike.
            assertNotNull(gateway.invoker(chatConfig(ModelProtocol.OPENAI), ModelChatCommand.class));
            assertNotNull(gateway.invoker(chatConfig(ModelProtocol.ANTHROPIC), ModelChatCommand.class));
            assertNotNull(gateway.invoker(imageConfig(), ImageCommand.class));
            assertNotNull(gateway.invoker(imageConfig(), ImageEditCommand.class));
            assertNotNull(gateway.invoker(audioConfig(), SpeechCommand.class));
            assertNotNull(gateway.invoker(audioConfig(), TranscriptionCommand.class));
            // Media traffic has one OpenAI route only: declaring Anthropic must not fall back to it.
            assertRouteMissing(() -> gateway.invoker(imageConfig(ModelProtocol.ANTHROPIC), ImageCommand.class));
            assertRouteMissing(() -> gateway.invoker(imageConfig(ModelProtocol.ANTHROPIC), ImageEditCommand.class));
            assertRouteMissing(() -> gateway.invoker(audioConfig(ModelProtocol.ANTHROPIC), SpeechCommand.class));
            assertNotNull(context.getBean("openAiImageModelProvider", ModelProvider.class)
                    .create(VisionModelConfig.builder().protocol(ModelProtocol.OPENAI)
                            .apiKey("test-key").modelName("openAi.image-test").build()));
        }
    }

    /** A route the protocol does not serve has to fail when it is asked to route, not silently fall back. */
    private static void assertRouteMissing(Runnable routing) {
        NoSuchModelProviderException error = assertThrows(NoSuchModelProviderException.class, routing::run);
        assertTrue(error.getMessage().contains("ANTHROPIC"));
    }

    @Test
    void applicationCanReplaceTheBuiltInImageProviderByName() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(CustomImageProvider.class, ModelProviderConfig.class);
            // A second provider for the same protocol and model interface fails the gateway at startup,
            // so a started context proves the application bean took the built-in one's place.
            context.refresh();
            var response = context.getBean(ModelGateway.class).invoke(
                    VisionModelConfig.builder().protocol(ModelProtocol.OPENAI).build(), ImageCommand.class,
                    () -> ImageCommand.builder().prompt("draw").build());
            assertSame(CustomImageProvider.RESPONSE, response);
        }
    }

    @Test
    void netStreamingCanSuspendBeforeTheFirstDelta() throws Exception {
        CountDownLatch requestArrived = new CountDownLatch(1);
        CountDownLatch releaseServer = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/provider/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                requestArrived.countDown();
                releaseServer.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(ModelProviderConfig.class, ModelConfiguration.class);
            context.refresh();
            try {
                TextModelConfig config = TextModelConfig.builder().protocol(ModelProtocol.OPENAI).stream(true).modelName("mock")
                        .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/provider/v1/chat/completions")
                        .apiKey("local-test").timeout(Duration.ofSeconds(8)).build();
                ModelInvoker<ModelChatCommand, ChatResponseEntity> invoker =
                        context.getBean(ModelGateway.class).invoker(config, ModelChatCommand.class);
                ExecutionControlSignal signal = new ExecutionControlSignal("idle-stream");
                StreamingModelResponseBehaveDecider handler = new StreamingModelResponseBehaveDecider(
                        new RuntimeEventPublisher(List.of()),
                        new AgentEventPublisher(List.of()),
                        StreamingModelResponseBehaveDecider.StreamingResponseContext.builder()
                                .executionId("idle-stream").responseId("1").future(new CompletableFuture<>()).build(),
                        signal);
                ModelChatCommand command = ModelChatCommand.builder().streaming(true).responseId("1").signal(signal)
                        .streamingChatResponseHandler(handler)
                        .chatRequest(ChatRequestEntity.builder().messages(List.of(UserMessageEntity.from("hello"))).build())
                        .build();
                CompletableFuture<ChatResponseEntity> outcome = CompletableFuture.supplyAsync(() -> {
                    try {
                        return invoker.invoke(() -> command);
                    } catch (RuntimeException error) {
                        throw error;
                    } catch (Exception error) {
                        throw new CompletionException(error);
                    }
                });

                assertTrue(requestArrived.await(5, TimeUnit.SECONDS));
                signal.requireSuspend();
                ExecutionException failure = assertThrows(ExecutionException.class, () -> outcome.get(3, TimeUnit.SECONDS));
                ExecutionInterruptedException interrupted = assertInstanceOf(ExecutionInterruptedException.class, failure.getCause());
                assertEquals(ExecutionInterruptedException.Kind.SUSPEND, interrupted.kind());
            } finally {
                releaseServer.countDown();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anApplicationBindingIsCollectedAlongsideTheBuiltInOnes() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(AppChatBinding.class, ModelProviderConfig.class);
            context.refresh();
            ModelGateway gateway = context.getBean(ModelGateway.class);

            // Only a collected bean can make a command the framework never bound routable.
            assertNotNull(gateway.invoker(TextModelConfig.builder().protocol(ModelProtocol.OPENAI)
                    .apiKey("test-key").modelName("test-model").build(), ApplicationCommand.class));
            // The built-ins are still there next to it.
            assertNotNull(gateway.invoker(chatConfig(ModelProtocol.OPENAI), ModelChatCommand.class));
        }
    }

    private static TextModelConfig chatConfig(ModelProtocol protocol) {
        return TextModelConfig.builder().protocol(protocol).apiKey("test-key").modelName("test-model").build();
    }

    private static VisionModelConfig imageConfig() {
        return imageConfig(ModelProtocol.OPENAI);
    }

    private static VisionModelConfig imageConfig(ModelProtocol protocol) {
        return VisionModelConfig.builder().protocol(protocol).apiKey("test-key").modelName("test-image").build();
    }

    private static AudioModelConfig audioConfig() {
        return audioConfig(ModelProtocol.OPENAI);
    }

    private static AudioModelConfig audioConfig(ModelProtocol protocol) {
        return AudioModelConfig.builder().protocol(protocol).apiKey("test-key").modelName("test-audio").build();
    }

    @Test
    void theEndpointPipelineCompletesTheUrlBeforeApplicationProcessorsSeeIt() {
        RecordingProcessor.seen.clear();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(RecordingProcessor.class, ModelProviderConfig.class);
            context.refresh();
            ModelGateway gateway = context.getBean(ModelGateway.class);

            TextModelConfig baseUrl = TextModelConfig.builder().protocol(ModelProtocol.OPENAI)
                    .apiKey("test-key").modelName("test-model")
                    .baseUrl("https://api.example/v1").appendEndpoint(true).build();

            assertNotNull(gateway.invoker(baseUrl, ModelChatCommand.class));
            assertEquals(List.of("https://api.example/v1/chat/completions"), RecordingProcessor.seen);
        }
    }

    /** An application processor that records what it was handed, so the order of the chain is visible. */
    @Configuration(proxyBeanMethods = false)
    static class RecordingProcessor {
        static final List<String> seen = new ArrayList<>();

        @Bean
        ModelConfigProcessor recordingConfigProcessor() {
            return (config, commandType) -> {
                seen.add(config.getBaseUrl());
                return config;
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomImageProvider {
        static final ChatResponseEntity RESPONSE = ChatResponseEntity.builder().build();
        static final ImageModel MODEL = prompt -> RESPONSE;

        @Bean("openAiImageModelProvider")
        ModelProvider<VisionModelConfig, ImageModel> openAiImageModelProvider() {
            return new ModelProvider<>() {
                public ModelProtocol protocol() { return ModelProtocol.OPENAI; }
                public Class<VisionModelConfig> configType() { return VisionModelConfig.class; }
                public Class<ImageModel> modelType() { return ImageModel.class; }
                public ImageModel create(VisionModelConfig config) { return MODEL; }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AppChatBinding {

        @Bean
        ModelInvokerBinding<TextModelConfig, ChatModel, ApplicationCommand, ChatResponseEntity> applicationChatBinding() {
            return new ModelInvokerBinding<>() {
                public Class<ApplicationCommand> commandType() { return ApplicationCommand.class; }
                public Class<ChatModel> modelType() { return ChatModel.class; }
                public Class<TextModelConfig> configType() { return TextModelConfig.class; }

                public ModelInvoker<ApplicationCommand, ChatResponseEntity> bind(ChatModel model) {
                    return command -> model.chat(command.get().request());
                }
            };
        }
    }

    /** A command the framework does not ship; only an application binding can route it. */
    static final class ApplicationCommand implements ModelCommand<TextModelConfig, ChatResponseEntity> {
        private final ChatRequestEntity request;

        private ApplicationCommand() {
            this(ChatRequestEntity.builder().messages(List.of(UserMessageEntity.from("hello"))).build());
        }

        private ApplicationCommand(ChatRequestEntity request) {
            this.request = request;
        }

        ChatRequestEntity request() { return request; }

        public String executionId() { return "execution"; }
        public String responseId() { return "response"; }
        public ExecutionControlSignal signal() { return null; }
        public ModelRetryConfig retryConfig() { return null; }
        public ModelInvocationUsage invocationUsage() { return null; }
        public Runnable beforeAttempt() { return null; }
        public Map<String, Object> eventMetaData() { return Map.of(); }
    }
}
