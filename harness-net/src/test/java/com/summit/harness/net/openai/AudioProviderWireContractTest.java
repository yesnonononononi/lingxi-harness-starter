package com.summit.harness.net.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Audio;
import com.summit.core.conf.AudioModelConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.exception.NonRetriableModelException;
import com.summit.core.exception.RetriableModelException;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.Transcription;
import com.summit.core.model.audio.TranscriptionOptions;
import com.sun.net.httpserver.HttpServer;
import com.summit.harness.net.openai.audio.DefaultAudioModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the audio model against a local server: binary speech output, multipart uploads, usage shapes. */
class AudioProviderWireContractTest {
    /** Complete endpoints: the model configuration names the address it is requested at. */
    private static final String SPEECH = "/v1/audio/speech";
    private static final String TRANSCRIPTIONS = "/v1/audio/transcriptions";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void speechPassesPerCallSpecificationsAndReturnsTheBytesAsOneAttachment() throws Exception {
        byte[] speech = "wav-bytes".getBytes(StandardCharsets.US_ASCII);
        try (Endpoint endpoint = new Endpoint(200, "audio/wav", speech)) {
            DefaultAudioModel model = endpoint.create(config(endpoint, SPEECH).build());

            ChatResponseEntity response = model.speech("你好", AudioGenerationOptions.builder()
                    .voice("ash").responseFormat("wav").speed(1.25).instructions("warm").build());

            Request request = endpoint.take();
            assertEquals("/v1/audio/speech", request.path());
            assertEquals("Bearer test-key", request.authorization());
            JsonNode body = mapper.readTree(request.body());
            assertEquals("tts-model", body.path("model").asText());
            assertEquals("你好", body.path("input").asText());
            assertEquals("ash", body.path("voice").asText());
            assertEquals("wav", body.path("response_format").asText());
            assertEquals(1.25, body.path("speed").asDouble());
            assertEquals("warm", body.path("instructions").asText());

            Audio produced = response.getMeta().getAudios().getFirst();
            assertEquals("audio/wav", produced.mimeType());
            assertArrayEquals(speech, Base64.getDecoder().decode(produced.getBase64Data()));
            assertEquals(1, response.getAiMessageEntity().getAudios().size());
            assertNull(response.getTokenUsage(), "speech reports no usage and must not claim an empty one");
        }
    }

    @Test
    void absentSpecificationsAreOmittedAndTheDefaultContainerIsMp3() throws Exception {
        try (Endpoint endpoint = new Endpoint(200, "audio/mpeg", "mp3-bytes".getBytes(StandardCharsets.US_ASCII))) {
            DefaultAudioModel model = endpoint.create(config(endpoint, SPEECH).build());

            Audio produced = model.speech("plain", null).getMeta().getAudios().getFirst();

            JsonNode body = mapper.readTree(endpoint.take().body());
            assertFalse(body.has("voice"));
            assertFalse(body.has("response_format"));
            assertEquals("audio/mpeg", produced.mimeType());
        }
    }

    @Test
    void speechFailuresFollowTheSharedRetryContract() throws Exception {
        try (Endpoint throttled = new Endpoint(429, "application/json",
                "{\"error\":{\"message\":\"slow down\"}}".getBytes(StandardCharsets.UTF_8))) {
            DefaultAudioModel model = throttled.create(config(throttled, SPEECH).build());
            RetriableModelException retriable = assertThrows(RetriableModelException.class, () -> model.speech("hi", null));
            assertTrue(retriable.getMessage().contains("429"));
            assertTrue(retriable.getMessage().contains("slow down"));
        }
        try (Endpoint rejected = new Endpoint(400, "application/json",
                "{\"error\":{\"message\":\"bad voice\"}}".getBytes(StandardCharsets.UTF_8))) {
            DefaultAudioModel model = rejected.create(config(rejected, SPEECH).build());
            NonRetriableModelException fatal = assertThrows(NonRetriableModelException.class, () -> model.speech("hi", null));
            assertTrue(fatal.getMessage().contains("bad voice"));
        }
    }

    @Test
    void transcriptionUploadsThePayloadAndReadsTokenUsage() throws Exception {
        try (Endpoint endpoint = new Endpoint(200, "application/json",
                "{\"text\":\"hello there\",\"usage\":{\"type\":\"tokens\",\"input_tokens\":5,\"output_tokens\":7,\"total_tokens\":12}}"
                        .getBytes(StandardCharsets.UTF_8))) {
            DefaultAudioModel model = endpoint.create(config(endpoint, TRANSCRIPTIONS).build());

            Transcription result = model.transcribe(Audio.from("YXVkaW8=", "audio/mpeg"),
                    TranscriptionOptions.builder().language("zh").responseFormat("json").build());

            Request request = endpoint.take();
            assertEquals("/v1/audio/transcriptions", request.path());
            assertTrue(request.body().contains("name=\"file\"; filename=\"audio.mp3\""), request.body());
            assertTrue(request.body().contains("Content-Type: audio/mpeg"), request.body());
            assertTrue(request.body().contains("name=\"model\"\r\n\r\ntts-model"), request.body());
            assertTrue(request.body().contains("name=\"language\"\r\n\r\nzh"), request.body());
            assertTrue(request.body().contains("name=\"response_format\"\r\n\r\njson"), request.body());
            assertEquals("hello there", result.text());
            assertEquals(12, result.usage().getTotalTokens());
            assertEquals(5, result.usage().getInputTokens().getInputTokens());
            assertEquals(7, result.usage().getOutputTokens().getOutputTokens());
        }
    }

    @Test
    void transcriptionKeepsTheBilledSecondsWhisperReports() throws Exception {
        try (Endpoint endpoint = new Endpoint(200, "application/json",
                "{\"text\":\"hi\",\"usage\":{\"type\":\"duration\",\"seconds\":12.5}}".getBytes(StandardCharsets.UTF_8))) {
            DefaultAudioModel model = endpoint.create(config(endpoint, TRANSCRIPTIONS).build());

            Transcription result = model.transcribe(Audio.from("YXVkaW8="), null);

            assertEquals("hi", result.text());
            assertEquals(12.5, result.durationSeconds());
            assertNull(result.usage(), "billed seconds are not tokens and must not be reported as such");
            assertTrue(endpoint.take().body().contains("filename=\"audio.mp3\""));
        }
    }

    @Test
    void transcriptionRejectsPayloadItCannotUpload() throws Exception {
        try (Endpoint endpoint = new Endpoint(200, "application/json", "{}".getBytes(StandardCharsets.UTF_8))) {
            DefaultAudioModel model = endpoint.create(config(endpoint, TRANSCRIPTIONS).build());
            assertThrows(NonRetriableModelException.class,
                    () -> model.transcribe(Audio.from(java.net.URI.create("https://audio.example/a.mp3")), null));
            assertThrows(NonRetriableModelException.class, () -> model.speech("  ", null));
        }
    }

    private AudioModelConfig.AudioModelConfigBuilder<?, ?> config(Endpoint endpoint, String path) {
        return AudioModelConfig.builder()
                .baseUrl(endpoint.endpoint(path))
                .apiKey("test-key")
                .modelName("tts-model")
                .timeout(java.time.Duration.ofSeconds(10));
    }

    private record Request(String path, String authorization, String body) {
    }

    private final class Endpoint implements AutoCloseable {
        private final HttpServer server;
        private final HttpClient client = HttpClient.newHttpClient();
        private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        private final int status;
        private final String contentType;
        private final byte[] responseBody;

        Endpoint(int status, String contentType, byte[] responseBody) throws IOException {
            this.status = status;
            this.contentType = contentType;
            this.responseBody = responseBody;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            this.server.createContext("/", exchange -> {
                byte[] received = exchange.getRequestBody().readAllBytes();
                requests.add(new Request(exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(received, StandardCharsets.UTF_8)));
                exchange.getResponseHeaders().set("Content-Type", contentType);
                exchange.sendResponseHeaders(status, responseBody.length);
                exchange.getResponseBody().write(responseBody);
            });
            this.server.start();
        }

        String endpoint(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        DefaultAudioModel create(AudioModelConfig config) {
            return new DefaultAudioModel(client, mapper, config);
        }

        Request take() throws InterruptedException {
            Request request = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(request);
            return request;
        }

        @Override
        public void close() {
            server.stop(0);
            client.close();
        }
    }
}
