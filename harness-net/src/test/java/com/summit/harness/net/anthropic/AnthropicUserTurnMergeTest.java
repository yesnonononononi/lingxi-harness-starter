package com.summit.harness.net.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Image;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.model.ModelProtocol;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.exception.NonRetriableModelException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * How {@link AnthropicModelRequest} merges turns, asserted on the JSON the provider receives.
 *
 * <p>This protocol takes one message per role. The runtime delivers tool images as a user turn of
 * their own right after the tool batch, which is exactly where a second consecutive user message
 * used to appear — and the image had nowhere legal to go.</p>
 */
class AnthropicUserTurnMergeTest {

    private static final String BASE64 = "iVBORw0KGgoAAAANSUhEUg==";

    private final ObjectMapper mapper = new ObjectMapper();

    /** The image turn joins the batch's {@code tool_result} message instead of opening a new one. */
    @Test
    void toolImagesJoinTheToolBatchTheyBelongTo() throws Exception {
        JsonNode messages = messagesOf(
                UserMessageEntity.from("please look"),
                toolCallRequesting("t1"),
                ToolMessageEntity.builder().id("t1").toolOutput("ok").build(),
                UserMessageEntity.from(Image.from(BASE64, "image/png"))
                        .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE));

        assertEquals(List.of("user", "assistant", "user"), roles(messages));
        JsonNode last = messages.get(2).path("content");
        assertEquals(2, last.size(), "one tool_result and one image, in one message: " + last);
        assertEquals("tool_result", last.get(0).path("type").asText());
        assertEquals("t1", last.get(0).path("tool_use_id").asText());
        assertEquals("image", last.get(1).path("type").asText());
        assertEquals(BASE64, last.get(1).at("/source/data").asText());
    }

    /** Two user turns in a row converge, so the provider never sees the same role twice. */
    @Test
    void adjacentUserTurnsConverge() throws Exception {
        JsonNode messages = messagesOf(
                UserMessageEntity.from("first"),
                UserMessageEntity.from("second"));

        assertEquals(List.of("user"), roles(messages));
        JsonNode content = messages.get(0).path("content");
        assertEquals(2, content.size(), "both turns must survive: " + content);
        assertEquals("first", content.get(0).path("text").asText());
        assertEquals("second", content.get(1).path("text").asText());
    }

    /**
     * A request made only of blank turns must fail where the framework can say so, rather than travel
     * as an empty message list and come back as an unreadable provider error.
     */
    @Test
    void aRequestWithNothingButABlankTurnIsRejectedHere() {
        assertThrows(NonRetriableModelException.class, () -> messagesOf(UserMessageEntity.from("   ")));
    }

    private JsonNode messagesOf(Message... messages) throws Exception {
        ChatRequestEntity request = ChatRequestEntity.builder().messages(List.of(messages)).build();
        TextModelConfig config = TextModelConfig.builder()
                .protocol(ModelProtocol.ANTHROPIC).baseUrl("https://api.anthropic.com").apiKey("test-key")
                .modelName("claude-sonnet-4-5").build();
        return mapper.readTree(mapper.writeValueAsString(AnthropicModelRequest.from(request, config, mapper)))
                .path("messages");
    }

    private static AiMessageEntity toolCallRequesting(String id) {
        return AiMessageEntity.builder()
                .toolCalls(List.of(ToolCallRequest.builder()
                        .id(id).name("capture").requestIndex(0).arguments("{}").build()))
                .build();
    }

    private static List<String> roles(JsonNode messages) {
        List<String> roles = new ArrayList<>();
        messages.forEach(message -> roles.add(message.path("role").asText()));
        return roles;
    }
}
