package anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.PdfFileContent;
import com.summit.core.conversation.message.content.TextContent;
import com.summit.core.exception.NonRetriableModelException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Witnesses the Messages shape of an inline PDF document and its size guard. */
class AnthropicPdfDocumentTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void pdfIsSentAsADocumentBlockWithBase64Source() throws Exception {
        AnthropicModelRequest request = AnthropicModelRequest.from(chatRequest(), config(10L * 1024 * 1024), mapper);

        JsonNode blocks = mapper.valueToTree(request).path("messages").get(0).path("content");
        assertEquals(2, blocks.size());
        assertEquals("text", blocks.get(0).path("type").asText());
        JsonNode document = blocks.get(1);
        assertEquals("document", document.path("type").asText());
        assertEquals("base64", document.path("source").path("type").asText());
        assertEquals("application/pdf", document.path("source").path("media_type").asText());
        assertEquals("JVBERi0xLjQK", document.path("source").path("data").asText());
    }

    @Test
    void documentAboveTheConfiguredBudgetFailsBeforeAnyRequestIsBuilt() {
        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class,
                () -> AnthropicModelRequest.from(chatRequest(), config(4), mapper));
        assertTrue(failure.getMessage().contains("maxPdfBytes"), failure.getMessage());
    }

    private ChatRequestEntity chatRequest() {
        return ChatRequestEntity.builder().messages(List.of(UserMessageEntity.builder().content(List.of(
                TextContent.from("summarize"),
                PdfFileContent.from("JVBERi0xLjQK", "report.pdf"))).build())).build();
    }

    private ModelConfig config(long maxPdfBytes) {
        return ModelConfig.builder().modelName("claude-sonnet-4-6").apiKey("test-key").maxPdfBytes(maxPdfBytes).build();
    }
}
