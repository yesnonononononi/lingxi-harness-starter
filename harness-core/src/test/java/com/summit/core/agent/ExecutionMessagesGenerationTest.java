package com.summit.core.agent;

import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.UserMessageEntity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
