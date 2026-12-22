package com.summit.harness.springbootautoconfigure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.model.ModelGateway;
import com.summit.core.model.ModelProtocol;
import com.summit.core.model.ModelProvider;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.sun.net.httpserver.HttpServer;
import com.summit.harness.net.openai.audio.DefaultAudioModel;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Checks that speech works from the request-level {@link AudioModelConfig} alone: the audio provider is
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
            var config = AudioModelConfig.builder()
                    .protocol(ModelProtocol.OPENAI)
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/audio/speech")
                    .apiKey("openAi.audio-key")
                    .modelName("openAi.tts-model")
                    .build();
            assertInstanceOf(DefaultAudioModel.class,
                    context.getBean("openAiAudioModelProvider", ModelProvider.class).create(config));
            assertFalse(context.containsBean("audioModelConfig"), "audio must not be configured through yaml");

            var voice = AudioGenerationOptions.builder().voice("coral").build();
            var response = context.getBean(ModelGateway.class).invoke(config, SpeechCommand.class,
                    () -> SpeechCommand.builder()
                            .responseId("openAi.audio-response").text("read me aloud").audioOptions(voice).build());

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
