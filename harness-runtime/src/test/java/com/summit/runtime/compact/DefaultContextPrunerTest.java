package com.summit.runtime.compact;

import com.summit.core.conversation.message.TokenUsageEntity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.CompactionState;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.ContextUpdateEvent;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.exception.TokenBudgetExceededException;
import com.summit.core.json.ExecutionJson;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.BoundaryChecker;
import com.summit.runtime.loop.AgentLoopStepRunner;
import com.summit.runtime.loop.DefaultLoopInterceptorProcessor;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.ContextListener;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

/** The fallback preserves user turns, assistant findings, and the latest complete user turn. */
class DefaultContextPrunerTest {

    /** Compaction trigger every fixture request declares, unless a case states its own ratio. */
    private static final double COMPACTION_THRESHOLD = 0.85;

    private final DefaultTokenizer tokenizer = new DefaultTokenizer();
    private final List<ContextUpdateEvent> events = new ArrayList<>();

    @Test
    void pruningKeepsPendingInputUntilAReplyAndPreservesTheRealUserTurn() {
        UserMessageEntity notification = user("new receipt").markPendingCompaction();
        Execution execution = execution(2_000, system("system"), user("question"),
                AiMessageEntity.builder().text("earlier reply").toolCalls(List.of(call("lookup", "{}"))).build(),
                tool("lookup", "result", false, 0), notification);
        DefaultContextPruner pruner = pruner();
        ContextCompactRequest request = new ContextCompactRequest(execution);

        pruner.compact(request);
        pruner.compact(request);

        assertSame(notification, execution.getMessages().getLast());
        assertTrue(hasTool(execution, "lookup"));
        assertEquals(false, notification.getAttrs().get(UserMessageEntity.COMPACT));

        execution.getMessages().add(AiMessageEntity.builder().text("receipt read").build());
        assertTrue(pruner.compact(request));
        assertEquals(true, ((UserMessageEntity) execution.getMessages().get(4)).getAttrs().get(UserMessageEntity.COMPACT));
        assertEquals(false, notification.getAttrs().get(UserMessageEntity.COMPACT));
        assertTrue(pruner.compact(request));
        assertEquals(List.of("question"), execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance).map(Message::text).toList());
    }

    @Test
    void keepsEveryAssistantTextAndDropsHistoricalToolArgumentsAndResults() {
        Execution execution = history(2_000, "{}", "old payload".repeat(2_000), "latest payload".repeat(50));
        List<Message> original = new ArrayList<>(execution.getMessages());

        assertTrue(pruner().compact(new ContextCompactRequest(execution)));

        assertEquals(List.of("earlier finding", "latest reasoning"), assistantTexts(execution));
        assertEquals(1, execution.getCompactionState().pruneGeneration());
        assertEquals("{\"path\":\"file\"}", lastAi(execution).getToolCalls().getFirst().arguments());
        assertSame(original.getLast(), execution.getMessages().getLast());
        assertTrue(((AiMessageEntity) execution.getMessages().get(2)).getToolCalls().isEmpty());
        assertFalse(hasTool(execution, "old"));
        assertEquals(List.of("question", "follow-up"), execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance).map(Message::text).toList());
    }

    @Test
    void largeHistoricalArgumentsAreRemovedWithoutReducingTheLatestTurn() {
        Execution execution = history(1_000, "x".repeat(10_000), "old output", "latest output");

        assertTrue(pruner().compact(new ContextCompactRequest(execution)));

        assertEquals(1, execution.getCompactionState().pruneGeneration());
        assertEquals(List.of("earlier finding", "latest reasoning"), assistantTexts(execution));
        AiMessageEntity earlier = (AiMessageEntity) execution.getMessages().get(2);
        assertTrue(earlier.getToolCalls() == null || earlier.getToolCalls().isEmpty());
        assertEquals(List.of("latest"), execution.getMessages().stream()
                .filter(ToolMessageEntity.class::isInstance)
                .map(ToolMessageEntity.class::cast).map(tool -> String.valueOf(tool.getId())).toList());
        assertEquals("latest output", findTool(execution, "latest").text());
    }

    @Test
    void removesHistoricalAssistantWithoutTextWhenItsCallsAreDropped() {
        Execution execution = history(1_000, "x".repeat(10_000), "old output", "latest output");
        ((AiMessageEntity) execution.getMessages().get(2)).setText(null);

        pruner().compact(new ContextCompactRequest(execution));

        assertEquals(List.of("latest reasoning"), assistantTexts(execution));
        assertEquals(5, execution.getMessages().size());
    }

    @Test
    void preservesEveryResultOfTheLatestParallelCallWithoutAnOutputCap() {
        ToolMessageEntity first = tool("a", "a".repeat(15_000), false, 0);
        ToolMessageEntity second = tool("b", "b".repeat(15_000), false, 0);
        Execution execution = execution(20_000, system("system"), user("question"),
                AiMessageEntity.builder().text("parallel work").toolCalls(List.of(
                        call("a", "{}"), call("b", "{}"))).build(), first, second);

        assertFalse(pruner().compact(new ContextCompactRequest(execution)));

        assertSame(first, findTool(execution, "a"));
        assertSame(second, findTool(execution, "b"));
        assertEquals(2, lastAi(execution).getToolCalls().size());
    }

    @Test
    void cannotDiscardTheLatestLargeOutputToMakeTheContextFit() {
        Execution execution = history(1_000, "{}", "old output", "latest output".repeat(2_000));
        List<Message> original = execution.getMessages();

        TokenBudgetExceededException error = assertThrows(TokenBudgetExceededException.class,
                () -> pruner().compact(new ContextCompactRequest(execution)));

        assertTrue(error.getMessage().contains("Increase the context budget"));
        assertTrue(error.getMessage().contains("Protected messages"));
        assertTrue(error.getMessage().chars().allMatch(character -> character < 128));
        assertSame(original, execution.getMessages());
        assertEquals(0, execution.getCompactionState().pruneGeneration());
        assertPairedEvents();
    }

    @Test
    void protectedMessagesAndAssistantTextOverflowFailsAtomically() {
        Execution execution = execution(1_000, system("s".repeat(4_000)), user("u".repeat(4_000)),
                AiMessageEntity.builder().text("older discovery".repeat(500)).build(),
                AiMessageEntity.builder().text("latest answer").build());
        List<Message> original = execution.getMessages();

        assertThrows(TokenBudgetExceededException.class,
                () -> pruner().compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertEquals(0, execution.getCompactionState().pruneGeneration());
        assertPairedEvents();
    }

    @Test
    void keepsSystemAndUserObjectsAndChronologyWhileRemovingHistoricalPairs() {
        SystemMessageEntity leading = system("leading");
        SystemMessageEntity attachment = system("business state");
        UserMessageEntity first = user("first");
        UserMessageEntity interleaved = user("injected input");
        Execution execution = execution(2_000, leading, first,
                AiMessageEntity.builder().text("earlier finding")
                        .toolCalls(List.of(call("a", "{}"), call("b", "{}"))).build(),
                tool("a", "a".repeat(9_000), false, 0), interleaved,
                tool("b", "b".repeat(9_000), false, 0), attachment,
                AiMessageEntity.builder().text("latest answer").build());

        pruner().compact(new ContextCompactRequest(execution));

        List<Message> messages = execution.getMessages();
        assertSame(leading, messages.get(0));
        assertSame(attachment, messages.get(1));
        assertSame(first, messages.get(2));
        assertSame(interleaved, messages.get(4));
        assertEquals(List.of("earlier finding", "latest answer"), assistantTexts(execution));
        assertTrue(messages.stream().noneMatch(ToolMessageEntity.class::isInstance));
        assertEquals(1, execution.getCompactionState().pruneGeneration());
    }

    @Test
    void historicalProjectionIsIdempotentRegardlessOfArgumentSize() {
        for (String arguments : List.of("{}", "x".repeat(10_000))) {
            events.clear();
            Execution execution = history(1_000, arguments, "old output".repeat(1_000), "latest output");
            DefaultContextPruner pruner = pruner();
            assertTrue(pruner.compact(new ContextCompactRequest(execution)));
            List<Message> first = new ArrayList<>(execution.getMessages());
            int stage = execution.getCompactionState().pruneGeneration();

            assertFalse(pruner.compact(new ContextCompactRequest(execution)));

            assertEquals(first, execution.getMessages());
            assertEquals(stage, execution.getCompactionState().pruneGeneration());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[output omitted: example]\n", "[output omitted: ", "[output omitted: 1B / exit=0]"})
    void historicalOutputsAreDroppedRegardlessOfTheirSpelling(String prefix) {
        String payload = prefix + "9".repeat(30_000) + "]";
        Execution execution = history(1_000, "{}", payload, "latest output");

        pruner().compact(new ContextCompactRequest(execution));

        assertFalse(hasTool(execution, "old"));
        assertEquals("latest output", findTool(execution, "latest").text());
    }

    @Test
    void removesStaleThinkingWithoutChangingSourceSnapshotOrToolArguments() {
        Execution execution = history(2_000, "{\"key\":42}", "old output", "latest output");
        AiMessageEntity original = lastAi(execution);
        original.setThinking("signed reasoning");
        original.setAttributes(Map.of("thinking_signature", "signature", "redacted_thinking", "encrypted"));

        pruner().compact(new ContextCompactRequest(execution));

        AiMessageEntity rewritten = lastAi(execution);
        assertNull(rewritten.getThinking());
        assertTrue(rewritten.getAttributes().isEmpty());
        assertEquals(original.getText(), rewritten.getText());
        assertEquals(original.getToolCalls(), rewritten.getToolCalls());
        assertEquals("signed reasoning", original.getThinking());
        assertEquals("signature", original.getAttributes().get("thinking_signature"));
    }

    @Test
    void incompleteGroupDefersTheWholeRewriteWithoutInvalidatingItsSignedPrefix() {
        Execution execution = history(20_000, "{}", "old output".repeat(2_000), "latest output");
        execution.getMessages().removeLast();
        lastAi(execution).setThinking("pending reasoning");
        lastAi(execution).setAttributes(Map.of("thinking_signature", "signed"));
        List<Message> original = execution.getMessages();

        assertFalse(pruner().compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertEquals("pending reasoning", lastAi(execution).getThinking());
        assertEquals(0, execution.getCompactionState().pruneGeneration());
        assertPairedEvents();
    }

    @Test
    void oversizedIncompleteGroupFailsWithoutChangingItsPendingCall() {
        Execution execution = execution(1_000, system("system"), user("question"),
                AiMessageEntity.builder().text("x".repeat(6_000))
                        .toolCalls(List.of(call("pending", "{}"))).build());
        List<Message> original = execution.getMessages();

        assertThrows(TokenBudgetExceededException.class,
                () -> pruner().compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertPairedEvents();
    }

    @Test
    void checkpointPrunesAgainAsNewWorkingGroupsAccumulate() {
        DefaultContextPruner pruner = pruner();
        BoundaryChecker checker = new BoundaryChecker(AgentConfig.builder().build(), tokenizer,
                DefaultConversationManager.builder().contextAttachmentProvider(id -> Optional.empty()).build(), pruner, null, null, null);
        Execution execution = history(2_000, "{}", "old output".repeat(2_000), "tiny latest result");

        checker.before(TokenUsageEntity.empty(), execution);
        assertEquals(1, execution.getCompactionState().pruneGeneration());
        findTool(execution, "latest").setToolOutput("large former latest result".repeat(1_000));
        execution.getMessages().add(AiMessageEntity.builder().text("next finding")
                .toolCalls(List.of(call("next", "{}"))).build());
        execution.getMessages().add(tool("next", "new latest", false, 0));

        checker.before(TokenUsageEntity.empty(), execution);

        assertTrue(tokenizer.count(execution.getMessages()) <= 2_000);
        assertFalse(hasTool(execution, "latest"));
        assertEquals("new latest", findTool(execution, "next").text());
        assertEquals(2, execution.getCompactionState().pruneGeneration());
        assertTrue(execution.getCompactionState().summaryUnavailable());
    }

    @Test
    void terminalOverflowEscapesTheSummaryFailureFallback() {
        AtomicInteger modelCalls = new AtomicInteger();
        AgentConfig config = AgentConfig.builder().build();
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(id -> Optional.empty()).build();
        ContextUsageReporter usage = reporter();
        DefaultModelCompacter compacter = TestCompactionModels.compacter(request -> {
            modelCalls.incrementAndGet();
            throw new IllegalStateException("offline model failure");
        }).conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();
        BoundaryChecker checker = new BoundaryChecker(config, tokenizer, conversations,
                new DefaultContextPruner(usage), compacter, null, null);
        Execution execution = history(1_000, "{}", "old output", "latest output".repeat(1_000));

        assertThrows(TokenBudgetExceededException.class, () -> checker.before(TokenUsageEntity.empty(), execution));

        assertEquals(1, modelCalls.get());
        assertTrue(execution.getCompactionState().summaryUnavailable());
        assertEquals(0, execution.getCompactionState().pruneGeneration());
    }

    @Test
    void businessAttachmentIsProtectedAndDoesNotDuplicateOnAnotherPass() {
        Execution execution = history(1_000, "x".repeat(10_000), "old output", "latest output");
        ContextAttachmentProvider attachments = id -> Optional.of("authoritative business plan");
        DefaultContextPruner pruner = new DefaultContextPruner(reporter(), attachments);

        assertTrue(pruner.compact(new ContextCompactRequest(execution)));
        assertFalse(pruner.compact(new ContextCompactRequest(execution)));

        assertEquals(1, execution.getCompactionState().pruneGeneration());
        assertEquals(1, execution.getMessages().stream()
                .filter(SystemMessageEntity.class::isInstance)
                .filter(message -> message.text().contains("authoritative business plan")).count());
    }

    @Test
    void businessAttachmentIsIncludedInTheTerminalBudgetCheck() {
        Execution execution = history(1_000, "{}", "old output", "latest output");
        List<Message> original = execution.getMessages();
        DefaultContextPruner pruner = new DefaultContextPruner(reporter(),
                id -> Optional.of("business plan".repeat(1_000)));

        assertThrows(TokenBudgetExceededException.class, () -> pruner.compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertEquals(0, execution.getCompactionState().pruneGeneration());
    }

    @Test
    void anotherSmallGroupInTheLatestTurnIsKeptInFull() {
        Execution execution = history(1_000, "x".repeat(10_000), "old output", "latest output");
        DefaultContextPruner pruner = pruner();
        pruner.compact(new ContextCompactRequest(execution));

        execution.getMessages().add(AiMessageEntity.builder().text("new finding")
                .toolCalls(List.of(call("next", "{}"))).build());
        execution.getMessages().add(tool("next", "new output", false, 0));

        assertFalse(pruner.compact(new ContextCompactRequest(execution)));

        assertEquals(1, execution.getCompactionState().pruneGeneration());
        assertEquals(List.of("earlier finding", "latest reasoning", "new finding"), assistantTexts(execution));
        assertEquals(2, execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance).count());
        assertEquals("new output", findTool(execution, "next").text());
    }

    @Test
    void orphanResultsAreRemovedWithoutDroppingAssistantFindings() {
        Execution execution = execution(1_000, system("system"), user("question"),
                tool("orphan", "unpaired", false, null), AiMessageEntity.builder().text("finding").build());

        assertTrue(pruner().compact(new ContextCompactRequest(execution)));

        assertEquals(List.of("finding"), assistantTexts(execution));
        assertEquals(3, execution.getMessages().size());
    }

    @Test
    void invalidToolPairFailsInsteadOfPublishingAPartialRewrite() {
        Execution execution = execution(1_000, system("system"), tool("late", "result", false, null),
                AiMessageEntity.builder().toolCalls(List.of(call("late", "{}"))).build());
        List<Message> original = execution.getMessages();

        assertThrows(IllegalStateException.class, () -> pruner().compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertPairedEvents();
    }

    @Test
    void emptyContextStillClosesTheEventPair() {
        Execution execution = execution(1_000);

        assertFalse(pruner().compact(new ContextCompactRequest(execution)));

        assertPairedEvents();
    }

    @Test
    void irreducibleOverflowStopsTheActualLoopBeforeInvokingTheMainModel() {
        AtomicInteger mainCalls = new AtomicInteger();
        AgentConfig config = AgentConfig.builder().build();
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        BoundaryChecker checker = new BoundaryChecker(config, tokenizer, conversations,
                new DefaultContextPruner(reporter()), null, null, null);

        RuntimeContext context = RuntimeContext.builder()
                .conversationManager(conversations)
                .tokenizer(tokenizer).usage(reporter())
                .runtimeBoundaryChecker(checker)
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(List.of()))
                .invoker(new DefaultChatModelInvoker(request -> {
                    mainCalls.incrementAndGet();
                    throw new AssertionError("An oversized request reached the main model");
                }))
                .build();

        Execution execution = history(1_000, "{}", "old output", "latest output".repeat(1_000));

        assertThrows(TokenBudgetExceededException.class, () -> new AgentLoopStepRunner(context)
                .run(execution, new ExecutionControlSignal(execution.getId())));

        assertEquals(0, mainCalls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void snapshotRestorationKeepsTheCompleteLatestUserTurn() throws Exception {
        Execution execution = history(1_000, "x".repeat(10_000), "old output", "latest output");
        DefaultContextPruner pruner = pruner();
        pruner.compact(new ContextCompactRequest(execution));

        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        Execution restored = mapper.readValue(mapper.writeValueAsBytes(execution), Execution.class);
        restored.getMessages().add(AiMessageEntity.builder().text("after restart")
                .toolCalls(List.of(call("resumed", "{}"))).build());
        restored.getMessages().add(tool("resumed", "restored output", false, 0));

        pruner.compact(new ContextCompactRequest(restored));

        assertEquals(1, restored.getCompactionState().pruneGeneration());
        assertEquals(List.of("earlier finding", "latest reasoning", "after restart"), assistantTexts(restored));
        assertEquals(2, restored.getMessages().stream().filter(ToolMessageEntity.class::isInstance).count());
        assertEquals("restored output", findTool(restored, "resumed").text());
    }

    @Test
    void completeLatestTurnIsRetainedEvenWhenItOccupiesMostOfTheContextBelowThreshold() {
        Execution execution = history(1_000, "{}", "old output", "x".repeat(1_800));
        AiMessageEntity another = AiMessageEntity.builder().text("next action")
                .toolCalls(List.of(call("next", "{\"pid\":42}"))).build();
        ToolMessageEntity result = tool("next", "complete result", false, 0);
        execution.getMessages().add(another);
        execution.getMessages().add(result);

        pruner().compact(new ContextCompactRequest(execution));

        assertEquals(1, execution.getCompactionState().pruneGeneration());
        assertEquals("x".repeat(1_800), findTool(execution, "latest").text());
        assertSame(another, lastAi(execution));
        assertSame(result, findTool(execution, "next"));
    }

    @Test
    void dominantLatestTurnKeepsAllAssistantTextAndTheLastCompleteParallelToolGroup() {
        String arguments = "{\"content\":\"" + "x".repeat(6_000) + "\"}";
        AiMessageEntity earlier = AiMessageEntity.builder().text("earlier action")
                .toolCalls(List.of(call("discarded", arguments))).build();
        AiMessageEntity latest = AiMessageEntity.builder().text("latest action")
                .toolCalls(List.of(call("a", "{\"path\":\"file\"}"), call("b", "{\"pid\":42}"))).build();
        ToolMessageEntity a = tool("a", "full file result", false, 0);
        ToolMessageEntity b = tool("b", "full process result", true, 7);
        Execution execution = execution(1_000, system("system"), user("question"), earlier, latest,
                b, tool("discarded", "delayed old result", false, 0), a);
        List<Message> original = new ArrayList<>(execution.getMessages());
        DefaultContextPruner pruner = pruner();

        assertTrue(pruner.compact(new ContextCompactRequest(execution)));

        assertEquals(List.of("earlier action", "latest action"), assistantTexts(execution));
        assertTrue(((AiMessageEntity) execution.getMessages().get(2)).getToolCalls().isEmpty());
        assertSame(latest, lastAi(execution));
        assertEquals(List.of(b, a), execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance).toList());
        assertEquals(2, execution.getCompactionState().pruneGeneration());
        assertEquals(arguments, ((AiMessageEntity) original.get(2)).getToolCalls().getFirst().arguments());
        assertFalse(pruner.compact(new ContextCompactRequest(execution)));
        assertEquals(2, execution.getCompactionState().pruneGeneration());
    }

    @Test
    void latestPlainAnswerIsKeptWhileEarlierCallsInThatTurnAreRemoved() {
        Execution execution = execution(1_000, system("system"), user("question"),
                AiMessageEntity.builder().toolCalls(List.of(call("old", "x".repeat(6_000)))).build(),
                tool("old", "old result", false, 0), AiMessageEntity.builder().text("final finding").build());

        pruner().compact(new ContextCompactRequest(execution));

        assertEquals(List.of("final finding"), assistantTexts(execution));
        assertEquals(3, execution.getMessages().size());
        assertEquals(2, execution.getCompactionState().pruneGeneration());
    }

    @Test
    void reachingConfiguredThresholdTriggersLatestTurnReductionEvenBelowTheHardBudget() {
        Execution execution = execution(1_000, system("s".repeat(300)), user("question"),
                AiMessageEntity.builder().text("first action").toolCalls(List.of(call("old", "{}"))).build(),
                tool("old", "x".repeat(1_500), false, 0), AiMessageEntity.builder().text("latest finding").build());
        int tokens = tokenizer.count(execution.getMessages());
        // The request declares a trigger at exactly the occupancy this fixture reaches.
        withWindow(execution, window(1_000, tokens / 1_000.0));
        assertTrue(tokens < 850, "the declared threshold must differ from the default and hard budget");

        pruner().compact(new ContextCompactRequest(execution));

        assertFalse(hasTool(execution, "old"));
        assertEquals(List.of("first action", "latest finding"), assistantTexts(execution));
        assertEquals(2, execution.getCompactionState().pruneGeneration());
        assertTrue(tokenizer.count(execution.getMessages()) < tokens);
    }

    /** The pruner reads the request window on every call, so the next call judges by the revision. */
    @Test
    void aWindowRevisedAfterTheFirstCallGovernsTheNextPrune() {
        Execution execution = execution(20_000, system("s".repeat(300)), user("question"),
                AiMessageEntity.builder().text("first action").toolCalls(List.of(call("old", "{}"))).build(),
                tool("old", "x".repeat(1_500), false, 0), AiMessageEntity.builder().text("latest finding").build());
        int tokens = tokenizer.count(execution.getMessages());

        assertFalse(pruner().compact(new ContextCompactRequest(execution)),
                "a request whose window has room keeps the history as it is");
        assertTrue(hasTool(execution, "old"));

        // The application states a budget the very same context now fills.
        withWindow(execution, window(tokens));

        assertTrue(pruner().compact(new ContextCompactRequest(execution)),
                "the next call judges by the revised window");
        assertFalse(hasTool(execution, "old"));
        assertEquals(2, execution.getCompactionState().pruneGeneration());
    }

    @ParameterizedTest
    @ValueSource(ints = {450, 451})
    void latestTurnAtOrBelowHalfCannotBeReducedDespiteReclaimableToolContent(int protectedTokens) {
        // Latest turn: 10 user tokens + 10 assistant tokens + 1 tool-name token + 429 output tokens = 450.
        Execution execution = execution(1_000, system("s".repeat(protectedTokens * 3)), user("u".repeat(30)),
                AiMessageEntity.builder().text("a".repeat(30)).toolCalls(List.of(call("old", "{}"))).build(),
                tool("old", "x".repeat(429 * 3), false, 0), AiMessageEntity.builder().text("").build());
        List<Message> original = execution.getMessages();

        TokenBudgetExceededException error = assertThrows(TokenBudgetExceededException.class,
                () -> pruner().compact(new ContextCompactRequest(execution)));

        assertTrue(error.getMessage().contains("does not occupy more than half"));
        assertSame(original, execution.getMessages());
        assertEquals(CompactionState.none(), execution.getCompactionState());
        assertPairedEvents();
    }

    @Test
    void overflowAfterReducingLatestTurnPreservesMessagesAndPersistedState() {
        Execution execution = execution(1_000, system("system"), user("question"),
                AiMessageEntity.builder().text("first action").toolCalls(List.of(call("old", "{}"))).build(),
                tool("old", "x".repeat(6_000), false, 0),
                AiMessageEntity.builder().text("latest action").toolCalls(List.of(call("latest", "{}"))).build(),
                tool("latest", "y".repeat(2_550), false, 0));
        CompactionState state = CompactionState.none().withSummaryGeneration(3).withPruneGeneration(1);
        execution.setCompactionState(state);
        List<Message> original = execution.getMessages();

        assertThrows(TokenBudgetExceededException.class, () -> pruner().compact(new ContextCompactRequest(execution)));

        assertSame(original, execution.getMessages());
        assertSame(state, execution.getCompactionState());
        assertEquals("x".repeat(6_000), findTool(execution, "old").text());
        assertPairedEvents();
    }

    @Test
    void priorSecondStageDoesNotForceRemovalOfToolsFromANewUserTurn() {
        Execution execution = history(1_000, "{}", "old output", "latest output");
        execution.setCompactionState(CompactionState.none().withPruneGeneration(2));
        execution.getMessages().add(user("new user turn"));
        AiMessageEntity first = AiMessageEntity.builder().text("first action")
                .toolCalls(List.of(call("first", "{}"))).build();
        execution.getMessages().add(first);
        execution.getMessages().add(tool("first", "full first result", false, 0));
        execution.getMessages().add(AiMessageEntity.builder().text("second action")
                .toolCalls(List.of(call("second", "{}"))).build());
        execution.getMessages().add(tool("second", "full second result", false, 0));

        pruner().compact(new ContextCompactRequest(execution));

        assertFalse(hasTool(execution, "latest"));
        assertEquals("full first result", findTool(execution, "first").text());
        assertEquals("full second result", findTool(execution, "second").text());
        assertSame(first, execution.getMessages().get(6));
    }

    @Test
    void successfulSummariesStillOverTheHardBudgetCannotEscapeToTheMainModel() {
        AtomicInteger summaryCalls = new AtomicInteger();
        AgentConfig config = AgentConfig.builder().build();
        DefaultConversationManager conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        ContextUsageReporter usage = reporter();
        DefaultModelCompacter summaries = TestCompactionModels.compacter(request -> {
            summaryCalls.incrementAndGet();
            return ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder()
                    .text("{\"summary\":\"usable summary\"}").build()).build();
        }).conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();

        BoundaryChecker checker = new BoundaryChecker(config, tokenizer, conversations,
                new DefaultContextPruner(usage), summaries, null, null);
        Execution execution = execution(1_000, system("system"), user("protected input".repeat(1_000)),
                AiMessageEntity.builder().text("latest finding").build());
        // This request allows two summarize attempts per trigger window.
        withWindow(execution, window(1_000).toBuilder().summaryAttempts(2).build());

        assertThrows(TokenBudgetExceededException.class, () -> checker.before(TokenUsageEntity.empty(), execution));

        assertEquals(2, summaryCalls.get());
        assertEquals(2, execution.getCompactionState().summaryAttempts());
        assertEquals(2, execution.getCompactionState().summaryGeneration());
        assertTrue(execution.getCompactionState().summaryUnavailable());
    }

    @Test
    void pruneKeepsOnlyTheNewestDynamicContextBlock() {
        UserMessageEntity newest = UserMessageEntity.from("<context> NEWEST").markContextContract();
        Execution execution = execution(20_000,
                SystemMessageEntity.builder().text("LEADING").build(),
                UserMessageEntity.from("<context> OLDEST").markContextContract(),
                UserMessageEntity.from("first question"),
                AiMessageEntity.builder().text("first answer").build(),
                newest,
                UserMessageEntity.from("second question"));

        pruner().compact(new ContextCompactRequest(execution));

        List<UserMessageEntity> blocks = execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance)
                .map(UserMessageEntity.class::cast)
                .filter(UserMessageEntity::hasContextContract)
                .toList();
        assertEquals(1, blocks.size(), "superseded background blocks are dropped: " + execution.getMessages());
        assertSame(newest, blocks.getFirst(),
                "the newest block survives: pruning must never drop the live background knowledge");
        assertTrue(execution.getMessages().stream().anyMatch(message -> "second question".equals(message.text())),
                "the current user turn is still there");
        assertFalse(pruner().compact(new ContextCompactRequest(execution)),
                "a second pass has nothing left to drop, so the prune reports no change");
    }

    /**
     * The image turn the runtime injects after a tool batch sits after the tools, so searching the
     * history from the end finds it first. It must not become the anchor: everything the real user
     * question asked for — the assistant call and its result — would then be one round too old and
     * pruned away.
     */
    @Test
    void anInjectedImageTurnDoesNotBecomeTheUserAnchor() {
        Execution execution = execution(1_000, system("system"),
                user("earlier question"),
                AiMessageEntity.builder().text("earlier finding")
                        .toolCalls(List.of(call("old", "x".repeat(10_000)))).build(),
                tool("old", "old output", false, 0),
                user("question"),
                AiMessageEntity.builder().text("work").toolCalls(List.of(call("lookup", "{}"))).build(),
                tool("lookup", "result", false, 0),
                UserMessageEntity.from("image").markRuntimeAuthored(UserMessageEntity.TOOL_IMAGE));

        assertTrue(pruner().compact(new ContextCompactRequest(execution)));

        assertTrue(hasTool(execution, "lookup"), "the tool round of the real question must survive");
        assertFalse(hasTool(execution, "old"), "the earlier round is the one that gets pruned");
        assertEquals(List.of("earlier question", "question", "image"), execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance).map(Message::text).toList());
    }

    /** Pruner over the reporter that captures this test's context events. */
    private DefaultContextPruner pruner() {
        return new DefaultContextPruner(reporter());
    }

    private ContextUsageReporter reporter() {
        return new ContextUsageReporter(tokenizer, new ContextEventPublisher(List.of(new ContextListener() {
            @Override public int order() { return 0; }
            @Override
            public void onContextUpdated(ContextUpdateEvent event) {
                events.add(event);
            }
        })), 1);
    }

    private void assertPairedEvents() {
        assertEquals(2, events.size());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_STARTED, events.getFirst().getPhase());
        assertEquals(ContextUpdateEvent.Phase.SQUEEZE_COMPLETED, events.getLast().getPhase());
        events.forEach(event -> assertEquals(ContextUpdateEvent.Band.PRUNE, event.getBand()));
    }

    /**
     * The context window a fixture request declares: the given input budget and the 0.85 trigger.
     *
     * @param inputTokens input token budget of one model request
     */
    private static ContextWindow window(int inputTokens) {
        return window(inputTokens, COMPACTION_THRESHOLD);
    }

    /**
     * The context window a fixture request declares: an input budget and the occupancy ratio that
     * starts compaction.
     *
     * @param inputTokens         input token budget of one model request
     * @param compactionThreshold occupancy ratio in (0,1) that opens the compaction band
     */
    private static ContextWindow window(int inputTokens, double compactionThreshold) {
        return ContextWindow.builder().inputTokens(inputTokens)
                .compactionThreshold(compactionThreshold).build();
    }

    /**
     * Re-declares the context window of a fixture request, for a case that revises it after the build.
     *
     * @param execution the execution whose request carries the window
     * @param window    the window the request declares from now on
     */
    private static void withWindow(Execution execution, ContextWindow window) {
        execution.getAgentRequest().getContextSpec().setContextWindow(window);
    }

    /**
     * History whose request declares the given input budget and the 0.85 compaction trigger.
     *
     * @param inputTokens input token budget of one model request
     */
    static Execution history(int inputTokens, String arguments, String oldOutput, String latestOutput) {
        return execution(inputTokens, system("system"), user("question"),
                AiMessageEntity.builder().text("earlier finding").toolCalls(List.of(call("old", arguments))).build(),
                tool("old", oldOutput, true, 7),
                user("follow-up"),
                AiMessageEntity.builder().text("latest reasoning")
                        .toolCalls(List.of(call("latest", "{\"path\":\"file\"}"))).build(),
                tool("latest", latestOutput, false, 0));
    }

    /**
     * Execution whose request declares the given input budget and the 0.85 compaction trigger, so
     * every component reads the window from the request instead of a start-up singleton.
     *
     * @param inputTokens input token budget of one model request
     */
    static Execution execution(int inputTokens, Message... messages) {
        List<Message> copy = new ArrayList<>(List.of(messages));
        return Execution.builder().id("two-stage")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(copy)
                                .contextWindow(window(inputTokens))
                                .build())
                        .build()).messages(copy).build();
    }

    private static ToolCallRequest call(String id, String arguments) {
        return new ToolCallRequest(id, "read", 0, arguments);
    }

    private static ToolMessageEntity tool(String id, String output, boolean error, Integer exitCode) {
        return ToolMessageEntity.builder().id(id).name("read").isError(error).exitCode(exitCode).toolOutput(output).build();
    }

    private static SystemMessageEntity system(String text) {
        return SystemMessageEntity.builder().text(text).build();
    }

    private static UserMessageEntity user(String text) {
        return UserMessageEntity.from(text);
    }

    private static ToolMessageEntity findTool(Execution execution, String id) {
        return execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance)
                .map(ToolMessageEntity.class::cast).filter(tool -> id.equals(tool.getId())).findFirst().orElseThrow();
    }

    private static boolean hasTool(Execution execution, String id) {
        return execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance)
                .map(ToolMessageEntity.class::cast).anyMatch(tool -> id.equals(tool.getId()));
    }

    private static AiMessageEntity lastAi(Execution execution) {
        return execution.getMessages().stream().filter(AiMessageEntity.class::isInstance)
                .map(AiMessageEntity.class::cast).reduce((first, second) -> second).orElseThrow();
    }

    private static List<String> assistantTexts(Execution execution) {
        return execution.getMessages().stream().filter(AiMessageEntity.class::isInstance).map(Message::text).toList();
    }
}
