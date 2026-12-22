package com.summit.harness.net.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.McpAuthMode;
import com.summit.core.conf.McpConfig;
import com.summit.core.conf.McpTransport;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolImage;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Image contents of one MCP answer, as the runtime receives them.
 *
 * <p>Each case here was a way for pixels to disappear silently: an answer that is nothing but an
 * image, structured content arriving next to an image, and the server-level switch being off. The
 * model must end up with the image, or with a sentence telling it why there is none — never with an
 * answer that merely looks empty.</p>
 */
class McpToolImageResultTest {

    private static final String BASE64 = "iVBORw0KGgoAAAANSUhEUg==";

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void anImageContentBecomesAnImageForTheModel() {
        ToolExecuteResult result = invoker(true).toResult(answerOf(
                List.of(text("captured"), image(BASE64, "image/webp"))));

        assertTrue(result.isSuccess(), result.getToolOutput());
        assertEquals("captured", result.getToolOutput());
        assertEquals(1, result.getImages().size());
        ToolImage carried = result.getImages().getFirst();
        assertEquals(BASE64, carried.image().getBase64Data());
        assertEquals("image/webp", carried.image().mimeType(), "the server's own media type must survive");
        assertEquals("mcp image 1", carried.caption());
    }

    /** An answer without a single text block is still a success: it did produce a picture. */
    @Test
    void anImageOnlyAnswerIsASuccess() {
        ToolExecuteResult result = invoker(true).toResult(answerOf(List.of(image(BASE64, "image/png"))));

        assertTrue(result.isSuccess(), result.getToolOutput());
        assertEquals("Returned 1 image(s).", result.getToolOutput());
        assertEquals(1, result.getImages().size());
    }

    /** Structured content used to be returned early, dropping the image of exactly these servers. */
    @Test
    void structuredContentAndImagesBothSurvive() {
        ToolExecuteResult result = invoker(true).toResult(
                McpSchema.CallToolResult.builder(List.of(image(BASE64, "image/png")))
                        .structuredContent(Map.of("value", 42))
                        .build());

        assertTrue(result.isSuccess(), result.getToolOutput());
        assertEquals("{\"value\":42}", result.getToolOutput());
        assertEquals(1, result.getImages().size());
    }

    /** Switched off, the image is dropped but the model is told, instead of seeing an empty answer. */
    @Test
    void switchedOffImagesAreReportedInsteadOfDropped() {
        ToolExecuteResult result = invoker(false).toResult(
                answerOf(List.of(text("captured"), image(BASE64, "image/png"))));

        assertTrue(result.isSuccess(), result.getToolOutput());
        assertFalse(result.hasImages());
        assertTrue(result.getToolOutput().startsWith("captured"), "the server's own text still leads");
        assertTrue(result.getToolOutput().contains("Skipped 1 image(s)"), result.getToolOutput());
    }

    /** An image-only answer with the switch off must not look like an empty answer either. */
    @Test
    void switchedOffImageOnlyAnswerStillExplainsItself() {
        ToolExecuteResult result = invoker(false).toResult(answerOf(List.of(image(BASE64, "image/png"))));

        assertFalse(result.hasImages());
        assertTrue(result.isSuccess(), result.getToolOutput());
        assertTrue(result.getToolOutput().contains("Skipped 1 image(s)"), result.getToolOutput());
    }

    /** An error answer carries the server's own diagnosis; pixels would only bury it. */
    @Test
    void anErrorAnswerCarriesNoImage() {
        ToolExecuteResult result = invoker(true).toResult(McpSchema.CallToolResult.builder(List.of(text("boom")))
                .isError(true)
                .build());

        assertFalse(result.isSuccess());
        assertEquals("boom", result.getToolOutput());
        assertFalse(result.hasImages());
    }

    /** A blank payload cannot be sent anywhere, so it is not an image for the model. */
    @Test
    void anImageWithoutPayloadIsNotCarried() {
        ToolExecuteResult result = invoker(true).toResult(answerOf(
                List.of(text("captured"), image("   ", "image/png"))));

        assertTrue(result.isSuccess(), result.getToolOutput());
        assertEquals("captured", result.getToolOutput());
        assertFalse(result.hasImages());
        assertFalse(result.getToolOutput().contains("Skipped"), "nothing was skipped, nothing was there");
    }

    /**
     * The switch is a property of the server, and the publication path is the only place that sees
     * it: a converter that forgot to pass it on would leave every server's images behind.
     */
    @Test
    void theServerSwitchReachesThePublishedExecutor() {
        McpResilientConnection connection = connection();
        try {
            ToolDefinition<?> definition = new McpToolConverter(
                    McpToolOptions.withPrefix("mcp_", server(false)), json)
                    .convert(remoteTool("capture"), connection);

            ToolExecuteResult result = ((McpToolInvoker) definition.executor())
                    .toResult(answerOf(List.of(image(BASE64, "image/png"))));

            assertFalse(result.hasImages(), "a server that does not forward images must not");
        } finally {
            connection.close();
        }
    }

    private McpToolInvoker invoker(boolean allowImages) {
        return new McpToolInvoker(connection(), "capture", json, allowImages);
    }

    private McpResilientConnection connection() {
        return McpTestSupport.connectionOf(() -> new McpTestSupport.CountingHandle(
                McpSessionFactory.connect(new FakeMcpTransport(), McpClientSettings.defaults(), server(false)),
                new AtomicInteger()));
    }

    private static McpConfig.MCP server(boolean allowImages) {
        return new McpConfig.MCP("fake", "fake server", McpTransport.STREAMABLE_HTTP,
                new McpConfig.StreamableHttp("https://fake.example/mcp", Map.of(),
                        Duration.ofSeconds(3), Duration.ofMillis(1_500)), 1_000,
                McpAuthMode.NONE, allowImages);
    }

    private static McpSchema.Tool remoteTool(String name) {
        return McpSchema.Tool.builder(name, Map.of("type", "object")).build();
    }

    private static McpSchema.CallToolResult answerOf(List<McpSchema.Content> content) {
        return McpSchema.CallToolResult.builder(content).build();
    }

    private static McpSchema.Content text(String value) {
        return McpSchema.TextContent.builder(value).build();
    }

    private static McpSchema.Content image(String data, String mimeType) {
        return new McpSchema.ImageContent(null, data, mimeType, null);
    }
}
