package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.compact.CompactInput;
import com.summit.core.compact.CompactInputCustomizer;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conversation.CheckpointSaver;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compact input customizer owns both halves of the compaction request: the history the model
 * summarizes and the rules it is given. A forked session relies on the first half to keep the
 * inherited transcript out of its own handoff, and on the second to label what the history still
 * contains — dropping either half silently brings the contamination back.
 */
class CompactInputCustomizerTest {

    private static final String SUMMARY_JSON = "{\"goal\":\"g\",\"summary\":\"s\",\"overturned\":[],"
            + "\"unresolved\":[],\"completed\":[],\"pending\":[],\"state\":\"DONE\"}";
    private static final String INHERITED = "INHERITED-TRANSCRIPT";
    private static final String OWN_QUESTION = "OWN-QUESTION";
    private static final String RULES = "INHERITED-WORK-IS-BACKGROUND";

    private final AtomicReference<ChatRequestEntity> compactRequest = new AtomicReference<>();
    private final ChatModel compactModel = request -> {
        compactRequest.set(request);
        return ChatResponseEntity.builder()
                .aiMessageEntity(AiMessageEntity.builder().text(SUMMARY_JSON).build())
                .build();
    };

    private DefaultModelCompacter compacter(CompactInputCustomizer customizer) {
        DefaultConversationManager conversations = DefaultConversationManager.builder()
                .contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        return DefaultModelCompacter.builder()
                .models(ignored -> compactModel)
                .executions(new InMemoryActiveExecutionRegistry())
                .conversationManager(conversations)
                .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(new ContextUsageReporter(new DefaultTokenizer(), 10_000,
                        new ContextEventPublisher(List.of()), 1))
                .summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE))
                .inputCustomizer(customizer)
                .build();
    }

    private Execution executionOfTwoTurns() {
        Execution execution = Execution.create(AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .systemPrompt("SYS-PROMPT")
                        .context(List.of(UserMessageEntity.from("占位")))
                        .build())
                .build(), "test");
        List<Message> messages = new ArrayList<>();
        messages.add(SystemMessageEntity.builder().text("SYS-PROMPT").build());
        messages.add(UserMessageEntity.from(INHERITED));
        messages.add(UserMessageEntity.from(OWN_QUESTION));
        execution.setMessages(messages);
        return execution;
    }

    @Test
    void customizerDropsInheritedHistoryAndAddsItsRules() {
        Execution execution = executionOfTwoTurns();

        boolean compacted = compacter((target, input) -> new CompactInput(
                input.messages().stream().filter(message -> !INHERITED.equals(message.text())).toList(),
                RULES)).compact(new ContextCompactRequest(execution));

        assertTrue(compacted, "摘要可用时必须真的改写上下文");
        List<Message> request = compactRequest.get().getMessages();
        assertTrue(request.get(0).text().contains(RULES), "应用规则必须进入压缩模型的系统提示");
        assertTrue(request.get(0).text().contains(ContextCompactionPrompt.BASE_COMPACTION_PROMPT),
                "应用规则是追加，不能替换框架自己的压缩提示");
        assertFalse(request.get(1).text().contains(INHERITED), "被裁掉的历史不得再出现在压缩模型的输入里");
        assertTrue(request.get(1).text().contains(OWN_QUESTION), "本会话自己的历史必须留下");
    }

    @Test
    void withoutCustomizerTheHistoryAndPromptStayAsIs() {
        Execution execution = executionOfTwoTurns();

        assertTrue(compacter(CompactInputCustomizer.NONE).compact(new ContextCompactRequest(execution)));

        List<Message> request = compactRequest.get().getMessages();
        assertTrue(request.get(0).text().contains(ContextCompactionPrompt.BASE_COMPACTION_PROMPT));
        assertFalse(request.get(0).text().contains(RULES));
        assertTrue(request.get(1).text().contains(INHERITED), "没有改写者时不得裁剪历史");
    }
}
