package com.summit.harness.net.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.Image;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The OpenAI side of a tool image: the injected turn has to reach the wire as an {@code image_url}
 * part, behind the tool message it belongs to.
 *
 * <p>Anthropic has its own test for the same turn. Both providers are checked because the image
 * travels as ordinary user content here, and a serializer that only handled text-only user turns
 * would drop it without a word.</p>
 */
class ToolImageWireContractTest {

    private static final String BASE64 = "iVBORw0KGgoAAAANSUhEUg==";

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void theInjectedTurnTravelsAsAnImageUrlBehindItsToolMessage() throws Exception {
        List<Message> messages = new ArrayList<>();
        messages.add(UserMessageEntity.from("please look"));
        messages.add(AiMessageEntity.builder()
                .toolCalls(List.of(ToolCallRequest.builder()
                        .id("t1").name("capture").requestIndex(0).arguments("{}").build()))
                .build());
        messages.add(ToolMessageEntity.builder().id("t1").toolOutput("captured").build());
        messages.add(UserMessageEntity.from("Images from the tool calls above (they are not part of what the user wrote):\n- capture (image 1)",
                        List.of(Image.from(BASE64, "image/png")))
                .markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE));

        JsonNode wire = new MessageSerializer(json).messagesArrayOf(messages, TextModelConfig.builder().build());

        assertEquals(4, wire.size(), "the tool message must survive next to the image turn: " + wire);
        assertEquals(List.of("user", "assistant", "tool", "user"), roles(wire));
        assertEquals("t1", wire.get(2).path("tool_call_id").asText());

        JsonNode content = wire.get(3).path("content");
        assertTrue(content.isArray(), "a turn carrying an image cannot be a plain string: " + content);
        assertEquals("text", content.get(0).path("type").asText());
        assertEquals("image_url", content.get(1).path("type").asText());
        assertEquals("data:image/png;base64," + BASE64,
                content.get(1).path("image_url").path("url").asText(),
                "the provider must receive the very bytes the tool produced");
    }

    private static List<String> roles(JsonNode messages) {
        List<String> roles = new ArrayList<>();
        messages.forEach(message -> roles.add(message.path("role").asText()));
        return roles;
    }
}
