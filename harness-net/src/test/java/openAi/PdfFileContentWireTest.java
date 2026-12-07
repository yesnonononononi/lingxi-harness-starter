package openAi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.PdfFileContent;
import com.summit.core.conversation.message.content.TextContent;
import com.summit.core.exception.NonRetriableModelException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Witnesses the Chat Completions shape of an inline PDF document and its size guard. */
class PdfFileContentWireTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final MessageSerializer serializer = new MessageSerializer(mapper);

    @Test
    void pdfIsSentAsAFilePartCarryingBase64DataAndItsName() throws Exception {
        ModelConfig config = ModelConfig.builder().modelName("gpt-test").build();
        String json = serializer.userMessageOf(UserMessageEntity.builder().content(List.of(
                TextContent.from("summarize"),
                PdfFileContent.from("JVBERi0xLjQK", "report.pdf"))).build(), config);

        JsonNode content = mapper.readTree(json).path("content");
        assertEquals(2, content.size());
        assertEquals("text", content.get(0).path("type").asText());
        JsonNode file = content.get(1);
        assertEquals("file", file.path("type").asText());
        assertEquals("report.pdf", file.path("file").path("filename").asText());
        assertEquals("data:application/pdf;base64,JVBERi0xLjQK",
                file.path("file").path("file_data").asText());
    }

    @Test
    void documentWithoutANameFallsBackToADefaultName() throws Exception {
        ModelConfig config = ModelConfig.builder().modelName("gpt-test").build();
        String json = serializer.userMessageOf(UserMessageEntity.builder().content(List.of(
                PdfFileContent.from("JVBERi0xLjQK", "  "))).build(), config);

        assertEquals("attachment.pdf",
                mapper.readTree(json).path("content").get(0).path("file").path("filename").asText());
    }

    @Test
    void documentAboveTheConfiguredBudgetFailsTheRequestInsteadOfBeingTruncated() {
        ModelConfig config = ModelConfig.builder().modelName("gpt-test").maxPdfBytes(4).build();
        UserMessageEntity message = UserMessageEntity.builder().content(List.of(
            PdfFileContent.from("JVBERi0xLjQK", "report.pdf"))).build();

        NonRetriableModelException failure = assertThrows(NonRetriableModelException.class,
                () -> serializer.userMessageOf(message, config));
        assertTrue(failure.getMessage().contains("9 bytes"), failure.getMessage());
        assertTrue(failure.getMessage().contains("maxPdfBytes"), failure.getMessage());
    }

    @Test
    void defaultBudgetRejectsNothingBelowTenMebibytes() {
        ModelConfig config = ModelConfig.builder().modelName("gpt-test").build();
        assertEquals(10L * 1024 * 1024, config.getMaxPdfBytes());
        assertDoesNotThrow(() -> serializer.userMessageOf(UserMessageEntity.builder().content(List.of(
                PdfFileContent.from("JVBERi0xLjQK", "report.pdf"))).build(), config));
    }
}
