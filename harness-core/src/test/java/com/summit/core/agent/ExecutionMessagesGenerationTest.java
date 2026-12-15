package com.summit.core.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.json.ExecutionJson;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

class ExecutionMessagesGenerationTest {

    @Test
    void replaceMessagesIncrementsGenerationWithoutTouchingContextRevision() {
        List<Message> initial = new ArrayList<>(List.of(UserMessageEntity.from("q1")));
        Execution execution = Execution.builder()
                .id("exec-gen-1")
                .agentId("agent-1")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder().context(initial).build())
                        .build())
                .messages(initial)
                .build();

        assertEquals(0L, execution.getMessagesGeneration());
        assertEquals(0L, execution.getContextRevision());

        List<Message> firstReplacement = new ArrayList<>(List.of(UserMessageEntity.from("q1-rewritten")));
        assertEquals(1L, execution.replaceMessages(firstReplacement));
        assertSame(firstReplacement, execution.getMessages());
        assertEquals(1L, execution.getMessagesGeneration());
        assertEquals(0L, execution.getContextRevision());

        List<Message> secondReplacement = new ArrayList<>(List.of(UserMessageEntity.from("q2-rewritten")));
        assertEquals(2L, execution.replaceMessages(secondReplacement));
        assertSame(secondReplacement, execution.getMessages());
        assertEquals(2L, execution.getMessagesGeneration());
        assertEquals(0L, execution.getContextRevision());

        List<Message> directSet = new ArrayList<>(List.of(UserMessageEntity.from("direct")));
        execution.setMessages(directSet);
        assertSame(directSet, execution.getMessages());
        assertEquals(2L, execution.getMessagesGeneration());
    }

    @Test
    void messagesGenerationIsTransientAndNotSerializedIntoExecutionSnapshots() throws Exception {
        List<Message> initial = new ArrayList<>(List.of(UserMessageEntity.from("q1")));
        Execution execution = Execution.builder()
                .id("exec-gen-json")
                .agentId("agent-1")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder().context(initial).build())
                        .build())
                .messages(initial)
                .build();

        execution.replaceMessages(new ArrayList<>(List.of(UserMessageEntity.from("q1-rewritten"))));
        assertEquals(1L, execution.getMessagesGeneration());

        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        String json = mapper.writeValueAsString(execution);
        JsonNode tree = mapper.readTree(json);
        assertFalse(tree.has("messagesGeneration"),
                "messagesGeneration must stay runtime-only and not appear in serialized snapshots");

        Execution restored = mapper.readValue(json, Execution.class);
        assertEquals(0L, restored.getMessagesGeneration());
    }
}
