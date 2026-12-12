package com.summit.harness.springbootautoconfigure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.DefaultModelProviderNames;
import com.summit.core.model.ModalityOptions;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.RequestModelInvokerFactory;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.AudioModel;
import com.sun.net.httpserver.HttpServer;
import openAi.audio.DefaultAudioModel;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Checks that speech works from the request-level {@link ModelConfig} alone: the audio provider is
 * registered by the framework, and no {@code lingxi.agent.model.conf.audio.*} property exists.
 */
class AudioModelRegistrationTest {

    @Test
    void speechRunsFromTheAgentRequestConfiguration() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> request = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/v1/audio/speech", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "speech".getBytes(StandardCharsets.US_ASCII);
            exchange.getResponseHeaders().set("Content-Type", "audio/mpeg");
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(ModelProviderConfig.class, ModelConfiguration.class);
            context.refresh();
            var config = ModelConfig.builder()
                    .provider(DefaultModelProviderNames.DEFAULT_AUDIO)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .apiKey("openAi.audio-key")
                    .modelName("openAi.tts-model")
                    .build();
            var registry = context.getBean("audioModelProviderRegistry", ModelProviderRegistry.class);
            assertInstanceOf(DefaultAudioModel.class, registry.create(config));
            assertFalse(context.containsBean("audioModelConfig"), "audio must not be configured through yaml");

            var selection = context.getBean(RequestModelInvokerFactory.class).select(config);
            assertFalse(selection.streaming());
            var response = selection.invoker().invoke(() -> ModelChatCommand.builder()
                    .responseId("openAi.audio-response")
                    .chatRequest(ChatRequestEntity.builder().messages(List.of(UserMessageEntity.from("read me aloud")))
                            .modalityOptions(ModalityOptions.builder()
                                    .audio(AudioGenerationOptions.builder().voice("coral").build()).build())
                            .build())
                    .build());

            var body = new ObjectMapper().readTree(request.get());
            assertEquals("Bearer openAi.audio-key", authorization.get());
            assertEquals("openAi.tts-model", body.path("model").asText());
            assertEquals("read me aloud", body.path("input").asText());
            assertEquals("coral", body.path("voice").asText());
            assertEquals("openAi.audio-response", response.getResponseId());
            var produced = response.getMeta().getAudios().getFirst();
            assertEquals("audio/mpeg", produced.mimeType());
            assertEquals("c3BlZWNo", produced.getBase64Data());
        } finally {
            server.stop(0);
        }
    }
}
