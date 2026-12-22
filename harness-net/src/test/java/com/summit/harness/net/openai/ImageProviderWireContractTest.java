package com.summit.harness.net.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.summit.core.agent.Image;
import com.summit.core.conf.ImageOptions;
import com.summit.core.conf.VisionModelConfig;
import com.summit.core.model.image.ImageGenerationOptions;
import com.summit.core.model.image.ImageModel;
import com.summit.harness.net.openai.image.DefaultImageModel;
import java.net.http.HttpClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the image model against a local server, including multipart uploads and retries. */
class ImageProviderWireContractTest {
    /** Complete endpoints: the model configuration names the address it is requested at. */
    private static final String GENERATIONS = "/v1/images/generations";
    private static final String EDITS = "/v1/images/edits";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void perCallSpecificationsInheritDefaultsAndReuseOneTransportWithoutMutatingConfiguration() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            var config = config(endpoint, GENERATIONS)
                    .headers(Map.of("X-Route", "images"))
                    .imageOptions(new ImageOptions("high", "1024x1024", 2)).build();
            var model = endpoint.create(config);
            assertEquals(2, model.generate("default").getMeta().getImages().size());
            assertSpecification(endpoint.take(), "1024x1024", "high", 2);
            assertEquals(2, model.generate("wide", new ImageGenerationOptions("1536x1024", null, null))
                    .getMeta().getImages().size());
            assertSpecification(endpoint.take(), "1536x1024", "high", 2);
            assertEquals(1, model.generate("one", new ImageGenerationOptions(null, "low", 1))
                    .getMeta().getImages().size());
            assertSpecification(endpoint.take(), "1024x1024", "low", 1);
            model.generate("legacy explicit count", 1);
            assertSpecification(endpoint.take(), "1024x1024", "high", 1);
            assertEquals("1024x1024", config.getImageOptions().size());
            assertEquals(2, config.getImageOptions().count());
            // Callers retain their mutable config, but already-created models keep a private snapshot.
            config.setModelName("changed");
            config.setImageOptions(null);
            model.generate("default again", ImageGenerationOptions.EMPTY);
            assertSpecification(endpoint.take(), "1024x1024", "high", 2);
        }
    }

    @Test
    void concurrentOverridesAreIsolatedAndLeaveTheDefaultModelIntact() throws Exception {
        try (Endpoint endpoint = new Endpoint(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var model = endpoint.create(config(endpoint, GENERATIONS)
                    .imageOptions(new ImageOptions("high", "1024x1024", null)).build());
            CountDownLatch start = new CountDownLatch(1);
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                String size = i % 2 == 0 ? "1536x1024" : "1024x1536";
                futures.add(workers.submit(() -> {
                    start.await();
                    model.generate(size, new ImageGenerationOptions(size, null, 1));
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get(10, TimeUnit.SECONDS);
            for (int i = 0; i < 8; i++) {
                var body = mapper.readTree(endpoint.take().body());
                assertEquals(body.path("prompt").asText(), body.path("size").asText());
                assertEquals("high", body.path("quality").asText());
            }
            model.generate("default");
            var body = mapper.readTree(endpoint.take().body());
            assertEquals("1024x1024", body.path("size").asText());
        }
    }

    private void assertSpecification(Request request, String size, String quality, int count) throws Exception {
        var body = mapper.readTree(request.body());
        assertEquals("openAi.image-test", body.path("model").asText());
        assertEquals(size, body.path("size").asText());
        assertEquals(quality, body.path("quality").asText());
        assertEquals(count, body.path("n").asInt());
        assertEquals("images", request.route());
        assertEquals("Bearer test-key", request.authorization());
    }

    @Test
    void singleAndBatchGenerationCarryOptionsAndParseImagesAndUsage() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            var model = endpoint.create(config(endpoint, GENERATIONS)
                    .headers(Map.of("X-Route", "images"))
                    .imageOptions(new ImageOptions("high", "1024x1024", null)).build());
            var single = model.generate("draw a tree");
            Request first = endpoint.take();
            var body = mapper.readTree(first.body());
            assertEquals("/v1/images/generations", first.path());
            assertEquals("Bearer test-key", first.authorization());
            assertEquals("images", first.route());
            assertEquals("openAi.image-test", body.path("model").asText());
            assertEquals("draw a tree", body.path("prompt").asText());
            assertEquals("high", body.path("quality").asText());
            assertEquals("1024x1024", body.path("size").asText());
            assertEquals(1, body.path("n").asInt());
            assertEquals("https://images.example/tree", single.getMeta().getImages().getFirst().getUrl().toString());
            assertEquals("revised tree", single.getMeta().getImages().getFirst().getRevisedPrompt());
            assertEquals(95, single.getTokenUsage().getTotalTokens());
            assertEquals(15, single.getTokenUsage().getInputTokens().getInputTokens());
            assertEquals(10, single.getTokenUsage().getInputTokens().getImageTokens());
            assertEquals(80, single.getTokenUsage().getOutputTokens().getOutputTokens());
            assertEquals(80, single.getTokenUsage().getOutputTokens().getImageTokens());

            var batch = model.generate("draw a tree", 2);
            assertEquals(2, mapper.readTree(endpoint.take().body()).path("n").asInt());
            assertEquals(2, batch.getMeta().getImages().size());
            assertEquals("c2Vjb25k", batch.getMeta().getImages().get(1).getBase64Data());
            assertEquals("image/jpeg", batch.getMeta().getImages().get(1).mimeType());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void absentOrBlankImageOptionsUseSdkDefaults(boolean blankOptions) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            var builder = config(endpoint, GENERATIONS);
            if (blankOptions) builder.imageOptions(new ImageOptions(" ", "", null));
            endpoint.create(builder.build()).generate("draw");
            Request request = endpoint.take();
            var body = mapper.readTree(request.body());
            assertFalse(body.has("size"));
            assertFalse(body.has("quality"));
            assertNull(request.route());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editsUploadImageAndOptionalMaskAsMultipart(boolean masked) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            var model = endpoint.create(config(endpoint, EDITS)
                    .headers(Map.of("X-Route", "edits"))
                    .imageOptions(new ImageOptions("high", "1024x1024", null)).build());
            Image image = Image.from(Base64.getEncoder().encodeToString("original-openAi.image-bytes".getBytes(StandardCharsets.UTF_8)), "image/jpeg");
            Image mask = Image.from(Base64.getEncoder().encodeToString("mask-openAi.image-bytes".getBytes(StandardCharsets.UTF_8)));
            var response = masked ? model.edit(image, mask, "replace sky") : model.edit(image, "replace sky");
            Request request = endpoint.take();
            assertEquals("/v1/images/edits", request.path());
            assertTrue(request.contentType().startsWith("multipart/form-data;"));
            assertEquals("edits", request.route());
            assertEquals("Bearer test-key", request.authorization());
            assertTrue(request.body().contains("name=\"image\"; filename=\"image.jpg\""), request.body());
            assertTrue(request.body().contains("image/jpeg"));
            assertTrue(request.body().contains("original-openAi.image-bytes"));
            assertEquals(masked, request.body().contains("name=\"mask\""));
            assertEquals(masked, request.body().contains("mask-openAi.image-bytes"));
            for (String value : new String[]{"name=\"model\"", "openAi.image-test", "name=\"prompt\"", "replace sky",
                    "name=\"quality\"", "high", "name=\"size\"", "1024x1024"}) {
                assertTrue(request.body().contains(value), request.body());
            }
            assertEquals(1, response.getMeta().getImages().size());
            assertEquals(95, response.getTokenUsage().getTotalTokens());
        }
    }

    @Test
    void editsSendOrderedReferencesAndMaskInOneMultipartRequest() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            ImageModel model = endpoint.create(config(endpoint, EDITS).build());
            Image first = Image.from("Zmlyc3Q=", "image/png");
            Image second = Image.from("c2Vjb25k", "image/jpeg");
            Image mask = Image.from("bWFzaw==", "image/png");

            model.editWithReferences(List.of(first, second), mask, "combine references", ImageGenerationOptions.EMPTY);

            Request request = endpoint.take();
            assertEquals("/v1/images/edits", request.path());
            String body = request.body();
            String firstPart = "name=\"image[]\"; filename=\"image[].png\"\r\nContent-Type: image/png\r\n\r\nfirst\r\n";
            String secondPart = "name=\"image[]\"; filename=\"image[].jpg\"\r\nContent-Type: image/jpeg\r\n\r\nsecond\r\n";
            String maskPart = "name=\"mask\"; filename=\"mask.png\"\r\nContent-Type: image/png\r\n\r\nmask\r\n";
            assertTrue(body.contains(firstPart), body);
            assertTrue(body.contains(secondPart), body);
            assertTrue(body.contains(maskPart), body);
            assertTrue(body.indexOf(firstPart) < body.indexOf(secondPart), body);
            assertEquals(2, body.split("name=\"image\\[\\]\"", -1).length - 1, body);
            assertTrue(endpoint.requests.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editOverridesReachMultipartWithoutMutatingDefaultsOrRebuildingTransport(boolean masked) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            VisionModelConfig configuration = config(endpoint, EDITS)
                    .headers(Map.of("X-Route", "edits"))
                    .imageOptions(new ImageOptions("high", "1024x1024", 2)).build();
            ImageModel model = endpoint.create(configuration);
            Image image = Image.from(Base64.getEncoder().encodeToString("original-openAi.image-bytes".getBytes(StandardCharsets.UTF_8)), "image/jpeg");
            Image mask = Image.from("bWFzaw==");
            ImageGenerationOptions options = new ImageGenerationOptions("1536x1024", "low", 1);
            if (masked) model.edit(image, mask, "polish", options);
            else model.edit(image, "polish", options);
            Request request = endpoint.take();
            assertEquals("/v1/images/edits", request.path());
            assertTrue(request.contentType().startsWith("multipart/form-data;"));
            assertEquals("edits", request.route());
            assertTrue(request.body().contains("original-openAi.image-bytes"));
            assertTrue(request.body().contains("1536x1024"));
            assertTrue(request.body().contains("low"));
            assertEquals(masked, request.body().contains("name=\"mask\""));
            model.edit(image, "legacy defaults");
            Request legacy = endpoint.take();
            assertTrue(legacy.body().contains("1024x1024"));
            assertTrue(legacy.body().contains("high"));
            model.edit(image, "inherit quality", new ImageGenerationOptions("1024x1536", null, null));
            Request inherited = endpoint.take();
            assertTrue(inherited.body().contains("1024x1536"));
            assertTrue(inherited.body().contains("high"));
            assertEquals("1024x1024", configuration.getImageOptions().size());
            assertEquals("high", configuration.getImageOptions().quality());
            assertEquals(2, configuration.getImageOptions().count());
            assertThrows(UnsupportedOperationException.class,
                    () -> model.edit(image, "batch", new ImageGenerationOptions(null, null, 2)));
            assertThrows(UnsupportedOperationException.class,
                    () -> model.edit(image, mask, "batch", new ImageGenerationOptions(null, null, 2)));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void modelSendsOneHttpAttemptRegardlessOfConfiguredRetries(int retries) throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            endpoint.failures.set(1);
            var model = endpoint.create(config(endpoint, GENERATIONS).maxRetries(retries).build());
            var options = new ImageGenerationOptions("1536x1024", null, null);
            assertThrows(com.summit.core.exception.RetriableModelException.class, () -> model.generate("draw", options));
            assertEquals(1, endpoint.requests.size());
            for (Request request : endpoint.requests) assertEquals("1536x1024", mapper.readTree(request.body()).path("size").asText());
        }
    }

    @Test
    void outputOverridesReachGenerationAndBothEditRequestsWithoutLeaking() throws Exception {
        try (Endpoint endpoint = new Endpoint()) {
            ImageModel model = endpoint.create(config(endpoint, GENERATIONS).build());
            ImageGenerationOptions options = new ImageGenerationOptions(null, null, 1, "transparent", "png");
            model.generate("draw", options);
            JsonNode body = mapper.readTree(endpoint.take().body());
            assertEquals("transparent", body.path("background").asText());
            assertEquals("png", body.path("output_format").asText());
            Image image = Image.from("aW1hZ2U=");
            // One configuration carries one endpoint, so the edit requests come from a model configured for them.
            ImageModel editor = endpoint.create(config(endpoint, EDITS).build());
            for (boolean masked : new boolean[]{false, true}) {
                if (masked) editor.edit(image, image, "edit", options);
                else editor.edit(image, "edit", options);
                Request request = endpoint.take();
                assertEquals("/v1/images/edits", request.path());
                assertTrue(request.body().contains("name=\"background\"\r\n\r\ntransparent"), request.body());
                assertTrue(request.body().contains("name=\"output_format\"\r\n\r\npng"), request.body());
                assertEquals(masked, request.body().contains("name=\"mask\""));
            }
            model.generate("default");
            JsonNode defaults = mapper.readTree(endpoint.take().body());
            assertFalse(defaults.has("background"));
            assertFalse(defaults.has("output_format"));
        }
    }

    private VisionModelConfig.VisionModelConfigBuilder<?, ?> config(Endpoint endpoint, String path) {
        return VisionModelConfig.builder().baseUrl(endpoint.endpoint(path)).apiKey("test-key").modelName("openAi.image-test")
                .timeout(Duration.ofSeconds(5)).maxRetries(0);
    }

    private record Request(String path, String contentType, String authorization, String route, String body) {}

    private final class Endpoint implements AutoCloseable {
        private final HttpClient client = HttpClient.newHttpClient();

        private ImageModel create(VisionModelConfig configuration) {
            return new DefaultImageModel(client, mapper, configuration.toBuilder().build());
        }
        private final HttpServer server;
        private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        private final AtomicInteger failures = new AtomicInteger();

        Endpoint() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    Request request = new Request(exchange.getRequestURI().getPath(), headers.getFirst("Content-Type"),
                            headers.getFirst("Authorization"), headers.getFirst("X-Route"),
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    requests.add(request);
                    boolean fail = failures.getAndDecrement() > 0;
                    String response = fail ? "{\"error\":{\"message\":\"retry\"}}" : """
                            {"created":1,"output_format":"jpeg","data":[
                            {"url":"https://images.example/tree","revised_prompt":"revised tree"},
                            {"b64_json":"c2Vjb25k"}],"usage":{"input_tokens":15,"output_tokens":80,"total_tokens":95,
                            "input_tokens_details":{"text_tokens":5,"image_tokens":10},
                            "output_tokens_details":{"image_tokens":80}}}
                            """;
                    if (!fail) {
                        var responseJson = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(response);
                        if (!request.path().endsWith("/generations")
                                || mapper.readTree(request.body()).path("n").asInt(1) == 1) {
                            ((com.fasterxml.jackson.databind.node.ArrayNode) responseJson.path("data")).remove(1);
                        }
                        response = mapper.writeValueAsString(responseJson);
                    }
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(fail ? 500 : 200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
        }

        String endpoint(String path) { return "http://127.0.0.1:" + server.getAddress().getPort() + path; }
        Request take() throws InterruptedException {
            Request request = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(request);
            return request;
        }
        public void close() { server.stop(0); client.close(); }
    }
}
