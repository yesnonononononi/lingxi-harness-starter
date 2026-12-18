package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.ContextUpdateEvent;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.*;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolResultType;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.BoundaryChecker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.ContextListener;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

/**
 * The regressions that must survive the compaction redesign (§8.1).
 *
 * <p>The four cases of the old suite that used the deleted truncation band are rewritten against
 * the prune band: pruning keeps historical assistant text and the latest user turn, always emits a paired
 * band-tagged squeeze event (also when it changes nothing), never rewrites system messages, and a
 * failing summary hands the checkpoint over to pruning instead of retrying the model.</p>
 */
class CompactionRegressionTest {
    /** Input budget every fixture request states, judged by the 0.85 trigger these cases encode. */
    private static final int MAX_TOKENS = 10_000;

    private final DefaultTokenizer tokenizer = new DefaultTokenizer();
    private final ContextUsageReporter usage = new ContextUsageReporter(tokenizer,
            new ContextEventPublisher(List.of()), 1);

    @Test
    void automaticAndToolCompactionUseTheSamePromptAndProtectedAttachment() {
        List<ChatRequestEntity> requests = new ArrayList<>();
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        DefaultModelCompacter compacter = TestCompactionModels.compacter(request -> {
            requests.add(request);
            return ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder()
                    .text("{\"summary\":\"summary\"}").build()).build();
        }).conversationManager(conversations).contextAttachmentProvider(id -> Optional.of("protected state"))
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();
        ArrayList<Message> history = new ArrayList<Message>(List.of(
                SystemMessageEntity.builder().text("system").build(), UserMessageEntity.from("history")));
        Execution execution = Execution.builder().id("e").messages(history)
                .agentRequest(AgentRequest.builder().contextSpec(ContextSpec.builder().context(history)
                        .contextWindow(window()).build()).build()).build();
        assertTrue(compacter.compact(new ContextCompactRequest(execution, null)));
        assertEquals(ToolResultType.CONTEXT_COMPACT,
                compacter.execute(ToolExecution.builder().executionId("e").args("{\"context\":\"history\"}").build()).getToolResultType());
        assertEquals(2, requests.size());
        assertEquals(requests.getFirst().getMessages().getFirst().text(), requests.getLast().getMessages().getFirst().text());
        for (ChatRequestEntity request : requests) assertTrue(request.getMessages().getLast().text().contains("protected state"));

        // Pruning runs on the rebuilt session and must never rewrite its system prefix.
        Execution rebuilt = executionWith(
                SystemMessageEntity.builder().text("system").build(),
                SystemMessageEntity.builder().text("summary").build(),
                UserMessageEntity.from("history"),
                AiMessageEntity.builder().toolCalls(List.of(new ToolCallRequest("c1", "read", 0, "{}"))).build(),
                ToolMessageEntity.builder().id("c1").name("read").toolOutput("x".repeat(3_000)).build(),
                UserMessageEntity.from("follow-up"),
                AiMessageEntity.builder().text("latest work").build());
        assertTrue(pruner().compact(new ContextCompactRequest(rebuilt, null)));
        assertEquals(List.of("system", "summary"), rebuilt.getMessages().stream()
                        .filter(SystemMessageEntity.class::isInstance).map(Message::text).toList(),
                "pruning keeps every system message, in order and untouched");
    }

    /**
     * The compact model reads a transcript, so the payload must declare itself as data and repeat the
     * task at its very end; agent-facing system notes must not be rendered as instructions either.
     */
    @Test
    void compactPayloadIsFramedAsDataAndEndsWithTheHandoffInstruction() {
        List<ChatRequestEntity> requests = new ArrayList<>();
        DefaultConversationManager conversations = DefaultConversationManager.builder()
                .contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        DefaultModelCompacter compacter = TestCompactionModels.compacter(request -> {
            requests.add(request);
            return ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder()
                    .text("{\"summary\":\"summary\"}").build()).build();
        }).conversationManager(conversations).contextAttachmentProvider(id -> Optional.of("goal state"))
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();

        Execution execution = executionWith(
                SystemMessageEntity.builder().text("agent system prompt").build(),
                SystemMessageEntity.builder().text("Continue the work from there.").build(),
                UserMessageEntity.from("help me with the bookmark bug"));

        assertTrue(compacter.compact(new ContextCompactRequest(execution, null)));

        String payload = requests.getFirst().getMessages().getLast().text();
        assertTrue(payload.startsWith(ContextCompactionPrompt.INPUT_HEADER), "the transcript is declared as data");
        assertTrue(payload.contains("[SystemNote]: Continue the work from there."),
                "a later system message is not rendered as an instruction");
        assertFalse(payload.contains("[System]: "), "no bare [System] label survives into the payload");
        assertFalse(payload.contains("agent system prompt"), "the leading system prompt is not summarized");
        assertTrue(payload.contains("[PROTECTED APPLICATION STATE]\ngoal state"));
        assertTrue(payload.endsWith(ContextCompactionPrompt.INPUT_FOOTER), "the task has the last word");
    }

    @Test
    void automaticCompactionUsesTheInjectedSummaryApplier() {
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        Execution execution = executionWith(UserMessageEntity.from("history"));
        List<String> outputs = new ArrayList<>();
        DefaultModelCompacter compacter = TestCompactionModels.compacter(request -> ChatResponseEntity.builder()
                        .aiMessageEntity(AiMessageEntity.builder().text("business summary output").build()).build())
                .conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier((raw, current) -> {
                    assertSame(execution, current);
                    outputs.add(raw);
                    conversations.rebuildContext("custom rendered summary", current, CheckpointSaver.NONE);
                    return true;
                }).build();

        assertTrue(compacter.compact(new ContextCompactRequest(execution, null)));
        assertEquals(List.of("business summary output"), outputs);
        assertTrue(execution.getMessages().stream().anyMatch(message -> message.text().contains("custom rendered summary")));
    }

    @Test
    void pruneKeepsHistoricalTextAndDropsToolCallsAndOutputs() {
        Execution execution = executionWith(
                SystemMessageEntity.builder().text("s".repeat(300)).build(),
                UserMessageEntity.from("u".repeat(300)),
                AiMessageEntity.builder().text("old turn")
                        .toolCalls(List.of(new ToolCallRequest("c1", "read", 0, "{}"))).build(),
                ToolMessageEntity.builder().id("c1").name("read").toolOutput("x".repeat(9_000)).build(),
                UserMessageEntity.from("follow-up"),
                AiMessageEntity.builder().text("latest work").build());

        assertTrue(pruner().compact(new ContextCompactRequest(execution, null)));

        assertEquals(5, execution.getMessages().size(), "the historical segment and latest answer survive");
        AiMessageEntity ai = assertInstanceOf(AiMessageEntity.class, execution.getMessages().get(2));
        assertEquals("old turn", ai.text(), "historical assistant text stays verbatim");
        assertTrue(ai.getToolCalls().isEmpty());
        assertTrue(execution.getMessages().stream().noneMatch(ToolMessageEntity.class::isInstance));
        assertEquals("follow-up", execution.getMessages().get(3).text());
    }

    @Test
    void pruneEmitsAPairedBandTaggedSqueeze() {
        List<ContextUpdateEvent> events = new ArrayList<>();
        DefaultContextPruner pruner = new DefaultContextPruner(capturingReporter(events));

        Execution trimmable = executionWith(
                SystemMessageEntity.builder().text("system").build(),
                UserMessageEntity.from("question"),
                AiMessageEntity.builder().toolCalls(List.of(new ToolCallRequest("c0", "read", 0, "{}"))).build(),
                ToolMessageEntity.builder().id("c0").name("read").toolOutput("x".repeat(100_000)).build(),
                AiMessageEntity.builder().text("latest work").build());

        assertTrue(pruner.compact(new ContextCompactRequest(trimmable, null)));
        assertEquals(2, events.size());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_STARTED, events.getFirst().getPhase());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_COMPLETED, events.getLast().getPhase());
        events.forEach(event -> assertEquals(ContextUpdateEvent.Band.PRUNE, event.getBand()));

        // A pass that trims nothing still closes the pair: a lone STARTED would leave consumers
        // stuck on the in-flight state until some unrelated event cleared it.
        events.clear();
        Execution alreadySmall = executionWith(
                SystemMessageEntity.builder().text("system").build(),
                UserMessageEntity.from("question"),
                AiMessageEntity.builder().toolCalls(List.of(new ToolCallRequest("c0", "read", 0, "{}"))).build(),
                ToolMessageEntity.builder().id("c0").name("read").toolOutput("tiny").build());
        assertFalse(pruner.compact(new ContextCompactRequest(alreadySmall, null)),
                "nothing to trim, yet the pass still reports itself");
        assertEquals(2, events.size());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_STARTED, events.getFirst().getPhase());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_COMPLETED, events.getLast().getPhase());
        events.forEach(event -> assertEquals(ContextUpdateEvent.Band.PRUNE, event.getBand()));
    }

    @Test
    void modelCompactionClosesTheSqueezePairOnFailureAndHandsOverToPrune() {
        List<ContextUpdateEvent> events = new ArrayList<>();
        List<Integer> modelCalls = new ArrayList<>();
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        DefaultModelCompacter compacter = TestCompactionModels.compacter(request -> {
            modelCalls.add(1);
            throw new IllegalStateException("model unavailable");
        }).conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(capturingReporter(events)).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();

        Execution execution = executionWith(
                SystemMessageEntity.builder().text("system").build(),
                UserMessageEntity.from("history"),
                AiMessageEntity.builder().toolCalls(List.of(new ToolCallRequest("c0", "read", 0, "{}"))).build(),
                ToolMessageEntity.builder().id("c0").name("read").toolOutput("x".repeat(30_000)).build(),
                AiMessageEntity.builder().text("latest work").build());

        assertFalse(compacter.compact(new ContextCompactRequest(execution, null)));
        assertEquals(2, events.size());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_STARTED, events.getFirst().getPhase());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_COMPLETED, events.getLast().getPhase());
        events.forEach(event -> assertEquals(ContextUpdateEvent.Band.SUMMARY, event.getBand()));

        // The next checkpoints must not call the failing model again: the summarize gate is closed,
        // so the checkpoint prunes instead.
        AgentConfig config = AgentConfig.builder().build();
        ContextUsageReporter boundaryUsage = capturingReporter(events);
        BoundaryChecker checker = new BoundaryChecker(config, tokenizer, conversations,
                new DefaultContextPruner(boundaryUsage), compacter, boundaryUsage, null);
        events.clear();

        checker.before(TokenUsageEntity.empty(), execution);
        int callsAfterFirstCheckpoint = modelCalls.size();
        assertEquals(2, callsAfterFirstCheckpoint,
                "the direct call plus one checkpoint attempt, and no more");
        checker.before(TokenUsageEntity.empty(), execution);
        checker.before(TokenUsageEntity.empty(), execution);
        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(callsAfterFirstCheckpoint, modelCalls.size(),
                "a failing summarize is never retried within the execution");
        assertTrue(execution.getCompactionState().summaryUnavailable());
        assertEquals(2, execution.getCompactionState().pruneGeneration(), "the dominant latest turn is reduced once");
        assertTrue(events.stream().anyMatch(event -> event.getBand() == ContextUpdateEvent.Band.PRUNE),
                "the closed summarize band hands the checkpoint over to pruning");
    }

    /** Reporter wired to a capturing listener: the tests assert on the emitted event sequence. */
    private ContextUsageReporter capturingReporter(List<ContextUpdateEvent> events) {
        return new ContextUsageReporter(tokenizer, new ContextEventPublisher(List.of(new ContextListener() {
            @Override public int order() { return 0; }
            @Override
            public void onContextUpdated(ContextUpdateEvent event) {
                events.add(event);
            }
        })), 1);
    }

    private DefaultContextPruner pruner() {
        return new DefaultContextPruner(usage);
    }

    /** The context window every fixture request states: the 10K budget and the 0.85 trigger. */
    private static ContextWindow window() {
        return ContextWindow.builder().inputTokens(MAX_TOKENS).compactionThreshold(0.85).build();
    }

    private static Execution executionWith(Message... messages) {
        List<Message> list = new ArrayList<>(List.of(messages));
        return Execution.builder().id("e").messages(list)
                .agentRequest(AgentRequest.builder().contextSpec(ContextSpec.builder().context(list)
                        .contextWindow(window()).build()).build()).build();
    }
}
