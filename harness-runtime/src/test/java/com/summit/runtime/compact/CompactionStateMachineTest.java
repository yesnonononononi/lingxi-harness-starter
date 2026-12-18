package com.summit.runtime.compact;

import com.summit.core.conversation.message.TokenUsageEntity;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.CompactionState;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.agent.Image;
import com.summit.core.agent.ImageWindow;
import com.summit.core.compact.ContextSqueezeRequest;
import com.summit.core.compact.ContextSqueezeRequest.SqueezeBand;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.conversation.api.ChatRequestEntity;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.exception.MaxStepsExceededException;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.loop.BoundaryChecker;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import com.summit.core.conversation.event.ContextEventPublisher;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.summit.core.conversation.CheckpointSaver;

/**
 * State machine of the summarize band (design §3.1, §3.3.4, §3.3.5) — cases 1 to 9 of §8.2.
 *
 * <p>These tests pin the two P0 regressions: the attempt counter is incremented <b>before</b> the
 * compact model is called (so a throwing call is counted), and a context rebuild never resets the
 * attempt counter nor clears the "summarization is closed" latch.</p>
 */
class CompactionStateMachineTest {

    /** Ratio above the model threshold: the summarize band is entered. */
    private static final double OVER_THRESHOLD = 0.95;
    /** Ratio in the safe zone: no band is entered. */
    private static final double SAFE_RATIO = 0.10;
    /** Model threshold used by the fixture policy. */
    private static final double MODEL_THRESHOLD = 0.85;
    /** A compact-model answer the summary resolver accepts. */
    private static final String SUMMARY_JSON = "{\"summary\":\"SUMMARY-ALPHA\",\"goal\":\"goal\"}";
    /** Marks the pre-compaction history so a test can prove it is no longer sent. */
    private static final String HISTORY_MARKER = "ORIGINAL-HISTORY-MARKER";

    private final List<ChatRequestEntity> requests = new ArrayList<>();
    private StubContextTokenizer tokenizer = new StubContextTokenizer(OVER_THRESHOLD);
    private DefaultConversationManager conversations =
            DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();

    @Test
    void imageWindowHonorsConfiguredHighAndLowWatermarks() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        BoundaryChecker checker = new BoundaryChecker(AgentConfig.builder().build(), tokenizer, conversations, null, null, null, null);
        Execution execution = execution();
        // The request states the inline image window: at most 4 images, 2 retained.
        execution.getAgentRequest().getContextSpec().setImageWindow(
                ImageWindow.builder().maxImages(4).retainImages(2).build());
        List<Image> images = IntStream.range(0, 5)
                .mapToObj(index -> Image.from(URI.create("https://example.test/configured-" + index))).toList();
        execution.getMessages().add(UserMessageEntity.from("images", images.subList(0, 4)));
        List<Message> original = execution.getMessages();

        checker.before(TokenUsageEntity.empty(), execution);
        assertSame(original, execution.getMessages());
        execution.getMessages().add(UserMessageEntity.from(images.getLast()));

        checker.before(TokenUsageEntity.empty(), execution);
        assertEquals(images.subList(3, 5), contextImages(execution));
    }

    @Test
    void imageWindowTrimsInOneBatchAndLeavesHeadroomBeforeRewritingAgain() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        BoundaryChecker checker = checker(answeringModel());
        Execution execution = execution();
        List<Image> images = IntStream.range(0, 16)
                .mapToObj(index -> Image.from(URI.create("https://example.test/image-" + index))).toList();
        UserMessageEntity early = UserMessageEntity.from("older images", images.subList(1, 12))
                .markPendingCompaction();
        execution.getMessages().add(UserMessageEntity.from(images.getFirst()));
        execution.getMessages().add(early);
        execution.getMessages().add(UserMessageEntity.from("newer images", images.subList(12, 15)));
        List<Message> original = execution.getMessages();

        checker.before(TokenUsageEntity.empty(), execution);
        assertSame(original, execution.getMessages(), "the high watermark itself must leave the prefix intact");

        execution.getMessages().add(UserMessageEntity.from(images.getLast()));
        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(images.subList(9, 16), contextImages(execution));
        UserMessageEntity retained = (UserMessageEntity) execution.getMessages().get(4);
        assertEquals("older images", retained.text());
        assertEquals(early.getAttrs(), retained.getAttrs());
        assertEquals(12, early.getContent().size(), "the request's original message must remain intact");
        assertTrue(requests.isEmpty(), "images must be trimmed even below the text compaction threshold");

        List<Message> trimmed = execution.getMessages();
        trimmed.add(UserMessageEntity.from(Image.from(URI.create("https://example.test/next"))));
        checker.before(TokenUsageEntity.empty(), execution);
        assertSame(trimmed, execution.getMessages(), "the next image must fit without another prefix rewrite");
        assertEquals(8, contextImages(execution).size());
    }

    @Test
    void imageBytesTriggerTrimmingEvenBelowTheImageCountLimit() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        BoundaryChecker checker = checker(answeringModel());
        Execution execution = execution();
        // Three images below the per-image ceiling but well above the combined one.
        Image oldest = Image.from("A".repeat(9 * 1024 * 1024));
        Image middle = Image.from("B".repeat(9 * 1024 * 1024));
        Image newest = Image.from("C".repeat(9 * 1024 * 1024));
        execution.getMessages().add(UserMessageEntity.from("image references", List.of(oldest, middle, newest)));

        checker.before(TokenUsageEntity.empty(), execution);

        List<Image> retained = contextImages(execution);
        assertEquals(1, retained.size());
        assertSame(newest, retained.getFirst());
        assertEquals("image references", execution.getMessages().getLast().text());
        assertTrue(requests.isEmpty());
    }

    /** A single payload above the shared ceiling is dropped even when it is the freshest image. */
    @Test
    void anImageAboveThePerImageCeilingIsDroppedDuringATrim() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        BoundaryChecker checker = new BoundaryChecker(AgentConfig.builder().build(), tokenizer, conversations, null, null, null, null);
        Execution execution = execution();
        // One image in the window: the single payload is judged by the per-image ceiling alone.
        execution.getAgentRequest().getContextSpec().setImageWindow(
                ImageWindow.builder().maxImages(1).retainImages(1).build());
        execution.getMessages().add(UserMessageEntity.from("image references", List.of(
                Image.from("A".repeat(1024)),
                Image.from("B".repeat((int) Image.MAX_INLINE_BASE64_LENGTH + 1)))));

        checker.before(TokenUsageEntity.empty(), execution);

        assertTrue(contextImages(execution).isEmpty());
        assertEquals("image references", execution.getMessages().getLast().text());
    }

    private static List<Image> contextImages(Execution execution) {
        return execution.getMessages().stream().filter(UserMessageEntity.class::isInstance)
                .map(UserMessageEntity.class::cast).flatMap(user -> user.getContent().stream())
                .filter(ImageContent.class::isInstance).map(ImageContent.class::cast).map(ImageContent::getImage)
                .toList();
    }

    // ---------------------------------------------------------------- Summary cases 1-9

    /** Case 1: one failure closes summarization, so the failing model is called exactly once. */
    @Test
    void summaryFailureDegradesOnceAndNeverRetriesWithinExecution() {
        Execution execution = execution(2);
        BoundaryChecker checker = checker(failingModel());

        for (int round = 0; round < 5; round++) {
            checker.before(TokenUsageEntity.empty(), execution);
            checker.after(TokenUsageEntity.empty(), execution);
        }

        assertEquals(1, requests.size(),
                "a failing compact model must be called once per execution, not once per checkpoint");
        CompactionState state = execution.getCompactionState();
        assertTrue(state.summaryUnavailable(), "a failed summarize closes summarization for the execution");
        assertEquals(1, state.summaryAttempts());
    }

    /** Case 2: a rerun re-summarizes the whole live context (previous summary + retained), not the compressed history. */
    @Test
    void summaryInputSummarizesTheWholeLiveContext() {
        Execution execution = execution(3);
        BoundaryChecker checker = checker(answeringModel());

        checker.before(TokenUsageEntity.empty(), execution);
        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(2, requests.size());
        String firstInput = payloadOf(requests.get(0));
        String secondInput = payloadOf(requests.get(1));
        assertTrue(firstInput.contains(HISTORY_MARKER),
                "the first round summarizes the rendered history: " + firstInput);
        assertTrue(secondInput.contains("SUMMARY-ALPHA"),
                "the previous summary is part of the live context and is re-summarized: " + secondInput);
        assertFalse(secondInput.contains("first answer"),
                "the compressed-away assistant turn is gone, not replayed: " + secondInput);
        assertTrue(secondInput.contains(HISTORY_MARKER),
                "every retained user turn stays in the live context and is re-summarized: " + secondInput);
    }

    /** Case 2b (regression): a chained summary folds in work produced after the previous rebuild. */
    @Test
    void summaryFoldsInMessagesAddedAfterRebuild() {
        Execution execution = execution(4);
        BoundaryChecker checker = checker(answeringModel());

        checker.before(TokenUsageEntity.empty(), execution); // first generation: summarize the history and rebuild

        // Work done after the rebuild: it must reach the next summary instead of being dropped.
        execution.getMessages().add(AiMessageEntity.builder().text("NEW-ASSISTANT-WORK").build());
        execution.getMessages().add(ToolMessageEntity.builder()
                .id("new-tool-call").name("manage_command").toolOutput("NEW-TOOL-RESULT-MARKER")
                .isError(false).build());

        checker.before(TokenUsageEntity.empty(), execution); // second generation must fold the appended work in

        assertEquals(2, requests.size());
        String secondInput = payloadOf(requests.get(1));
        assertTrue(secondInput.contains("SUMMARY-ALPHA"),
                "the chained round still carries the previous summary: " + secondInput);
        assertTrue(secondInput.contains("NEW-TOOL-RESULT-MARKER"),
                "a chained summary must fold in tool results produced after the rebuild: " + secondInput);
    }

    /** Case 3: at the attempt budget the last result is accepted and summarization is closed. */
    @Test
    void chainedSummaryStopsAtMaxAttemptsAndAcceptsOversizedResult() {
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());

        for (int round = 0; round < 4; round++) {
            checker.before(TokenUsageEntity.empty(), execution);
        }

        assertEquals(2, requests.size(), "the attempt budget caps how often the model is called");
        CompactionState state = execution.getCompactionState();
        assertEquals(2, state.summaryAttempts());
        assertEquals(2, state.summaryGeneration(), "both successful rebuilds are recorded");
        assertTrue(state.summaryUnavailable(),
                "spending the budget while still over the threshold accepts the result and closes summarization");
    }

    /** Case 4: an unconfigured budget means a single attempt. */
    @Test
    void summaryAttemptsDefaultsToSingleWhenUnconfigured() {
        Execution execution = execution(null);
        BoundaryChecker checker = checker(answeringModel());

        for (int round = 0; round < 3; round++) {
            checker.before(TokenUsageEntity.empty(), execution);
        }

        assertEquals(1, requests.size(), "without a configured budget only one attempt is allowed");
        assertTrue(execution.getCompactionState().summaryUnavailable());
    }

    /** Case 5: a rebuild that lands in the safe zone opens a new trigger window. */
    @Test
    void summaryAttemptsResetsPerTriggerWindow() {
        tokenizer = new StubContextTokenizer(OVER_THRESHOLD, SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());

        checker.before(TokenUsageEntity.empty(), execution);

        CompactionState afterSafeRebuild = execution.getCompactionState();
        assertEquals(1, afterSafeRebuild.summaryGeneration());
        assertEquals(0, afterSafeRebuild.summaryAttempts(),
                "observing the safe zone resets the attempt counter of the window");
        assertFalse(afterSafeRebuild.summaryUnavailable());

        tokenizer.ratio(OVER_THRESHOLD);
        execution.setContextTokenBaseline(null); // The scripted estimator changed independently of the messages.
        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(2, requests.size(), "a new window may summarize again");
        assertEquals(2, execution.getCompactionState().summaryGeneration());
    }

    /** Case 6: the unavailable latch is execution-level and no rebuild may clear it. */
    @Test
    void summaryUnavailableStaysTrueForWholeExecution() {
        Execution execution = execution(2);
        BoundaryChecker checker = checker(failingModel());
        checker.before(TokenUsageEntity.empty(), execution);
        assertTrue(execution.getCompactionState().summaryUnavailable());

        conversations.rebuildContext("a summary produced by another path", execution, CheckpointSaver.NONE);

        assertTrue(execution.getCompactionState().summaryUnavailable(),
                "a rebuild must never clear the unavailable latch");
        assertEquals(1, execution.getCompactionState().summaryAttempts());

        tokenizer.ratio(SAFE_RATIO);
        checker.before(TokenUsageEntity.empty(), execution);
        assertTrue(execution.getCompactionState().summaryUnavailable());
        assertEquals(1, requests.size(), "no further model call happens once summarization is closed");
    }

    /** Case 7: a rebuild advances the summary generation and invalidates the current prune. */
    @Test
    void summaryRebuildResetsPruneGeneration() {
        conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        Execution execution = execution();
        execution.setCompactionState(
                CompactionState.none().withSummaryGeneration(2).withPruneGeneration(1));

        conversations.rebuildContext("rebuilt summary", execution, CheckpointSaver.NONE);

        CompactionState state = execution.getCompactionState();
        assertEquals(0, state.pruneGeneration(), "a new generation starts un-pruned");
        assertEquals(3, state.summaryGeneration());
    }

    /** Case 8 (P0-1 regression): two rebuilds later the attempt counter and the latch are intact. */
    @Test
    void rebuildDoesNotResetAttemptsOrUnavailable() {
        conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        Execution execution = execution();
        execution.setCompactionState(new CompactionState(1, 1, true, 1, null));

        conversations.rebuildContext("first rebuilt summary", execution, CheckpointSaver.NONE);
        conversations.rebuildContext("second rebuilt summary", execution, CheckpointSaver.NONE);

        CompactionState state = execution.getCompactionState();
        assertEquals(1, state.summaryAttempts(), "a rebuild must never reset the attempt counter");
        assertTrue(state.summaryUnavailable(), "a rebuild must never clear the unavailable latch");
        assertEquals(3, state.summaryGeneration());
        assertEquals(0, state.pruneGeneration());
    }

    /** Case 9 (P0-1 regression): the attempt is counted before the model call, exception included. */
    @Test
    void attemptsIncrementsBeforeModelCallNotAfter() {
        Execution execution = execution(2);
        List<Integer> attemptsSeenByModel = new ArrayList<>();
        ChatModel model = request -> {
            attemptsSeenByModel.add(execution.getCompactionState().summaryAttempts());
            throw new IllegalStateException("compact model unavailable");
        };
        BoundaryChecker checker = checker(model);

        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(List.of(1), attemptsSeenByModel,
                "the attempt must already be counted when the compact model is invoked");
        assertEquals(1, execution.getCompactionState().summaryAttempts(),
                "an exception path must not lose the attempt");
        assertTrue(execution.getCompactionState().summaryUnavailable());
    }

    // ---------------------------------------------------------------- Window revisions

    /**
     * The request states the window and may revise it mid-run: a budget the context now fills is
     * judged by the very next checkpoint, and the verdict records which window reached it.
     */
    @Test
    void aWindowShrunkInPlaceMovesTheNextCheckpointIntoTheSummarizeBand() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());

        checker.before(TokenUsageEntity.empty(), execution);
        assertTrue(requests.isEmpty(), "under the declared 100K budget the context sits in the safe zone");

        // The application shrinks the budget in place: at 10K tokens the request is exactly full.
        ContextWindow revised = window(2).toBuilder().inputTokens(10_000).build();
        execution.getAgentRequest().getContextSpec().setContextWindow(revised);

        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(1, requests.size(), "the revised window is judged by the very next checkpoint");
        assertEquals(revised, execution.getCompactionState().latchedWindow(),
                "the verdict records the window it was reached under");
    }

    /** The after checkpoint honours the revision too: a verdict of the old window is stale there. */
    @Test
    void wideningTheWindowAtTheAfterCheckpointReturnsToTheSafeZone() {
        Execution execution = execution(1);
        BoundaryChecker checker = checker(failingModel());

        checker.before(TokenUsageEntity.empty(), execution);
        CompactionState closed = execution.getCompactionState();
        assertEquals(1, requests.size());
        assertTrue(closed.summaryUnavailable());
        assertEquals(window(1), closed.latchedWindow());

        // The application raises the budget in place: the same 10K tokens now fit with room to spare.
        execution.getAgentRequest().getContextSpec().setContextWindow(
                window(1).toBuilder().inputTokens(200_000).build());

        checker.after(TokenUsageEntity.empty(), execution);

        CompactionState reopened = execution.getCompactionState();
        assertEquals(0, reopened.summaryAttempts(), "a revised window opens a fresh summarize budget");
        assertNull(reopened.latchedWindow(), "the verdict of the revised-away window no longer applies");
        assertEquals(1, requests.size(), "the widened context sits in the safe zone, so nothing runs");
    }

    /** Only the context window judges the summarize band: an image window revision leaves it intact. */
    @Test
    void revisingTheImageWindowLeavesTheSummaryVerdictIntact() {
        Execution execution = execution(2);
        BoundaryChecker checker = checker(failingModel());

        checker.before(TokenUsageEntity.empty(), execution);
        CompactionState closed = execution.getCompactionState();
        assertTrue(closed.summaryUnavailable());

        execution.getAgentRequest().getContextSpec().setImageWindow(ImageWindow.builder().maxImages(4).build());

        checker.before(TokenUsageEntity.empty(), execution);

        assertEquals(1, requests.size(), "a revised image window must not reopen the closed summarize band");
        CompactionState after = execution.getCompactionState();
        assertEquals(closed.summaryAttempts(), after.summaryAttempts());
        assertEquals(closed.latchedWindow(), after.latchedWindow());
    }

    /** The band starts at the declared threshold itself, not one token above it. */
    @Test
    void theSummarizeBandStartsAtTheDeclaredThresholdExactly() {
        tokenizer = new StubContextTokenizer(MODEL_THRESHOLD);
        Execution execution = execution(2);

        checker(answeringModel()).before(TokenUsageEntity.empty(), execution);

        assertEquals(1, requests.size(), "a context exactly at the declared ratio is already over the line");
    }

    /** The after checkpoint judges and compacts by itself, exactly as the before checkpoint does. */
    @Test
    void theAfterCheckpointCompactsOnItsOwn() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());

        checker.before(TokenUsageEntity.empty(), execution);
        assertTrue(requests.isEmpty(), "a round that ends in the safe zone compacts nothing");

        // The model round pushed the context over the trigger the request states.
        tokenizer.ratio(OVER_THRESHOLD);
        execution.setContextTokenBaseline(null);
        TokenUsageEntity baseline = TokenUsageEntity.empty();
        checker.after(baseline, execution);

        assertEquals(1, requests.size(), "the after checkpoint judges the round it closes");
        assertEquals(1, execution.getCompactionState().summaryGeneration());
        assertTrue(baseline.getTotalTokens() > 0, "the checkpoint refreshes the shared baseline");
    }

    /** The public judgment is pure and reads the window the request states right now. */
    @Test
    void thePublicJudgmentReadsTheLiveWindowWithoutWritingState() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());
        TokenUsageEntity baseline = TokenUsageEntity.empty();
        baseline.setTotalTokens(20_000);
        CompactionState before = execution.getCompactionState();

        assertEquals(SqueezeBand.NONE, checker.shouldSqueezeContext(baseline, execution, false).band(),
                "20K tokens fit the 100K budget the request states");

        execution.getAgentRequest().getContextSpec().setContextWindow(window(2).toBuilder().inputTokens(20_000).build());

        assertEquals(SqueezeBand.SUMMARIZE, checker.shouldSqueezeContext(baseline, execution, false).band(),
                "the judgment divides by the window in force now, not by one captured earlier");
        assertEquals(before, execution.getCompactionState(), "a pure judgment writes no state");
    }

    /** A recalculation recounts the context and divides it by the live budget, not by the baseline. */
    @Test
    void recalculatingTheJudgmentDividesTheLiveBudget() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());
        TokenUsageEntity baseline = TokenUsageEntity.empty();
        baseline.setTotalTokens(99_000);

        assertEquals(SqueezeBand.NONE, checker.shouldSqueezeContext(baseline, execution, true).band(),
                "10K recounted tokens are a tenth of the 100K budget, whatever the stale baseline says");
    }

    /** The checkpoint itself enforces the step budget the execution declares. */
    @Test
    void theCheckpointEnforcesTheStepBudgetDeclaredOnTheExecution() {
        tokenizer = new StubContextTokenizer(SAFE_RATIO);
        Execution execution = execution(2);
        BoundaryChecker checker = checker(answeringModel());
        execution.setMaxSteps(3);
        execution.setModelAttempts(2);

        assertDoesNotThrow(() -> checker.before(TokenUsageEntity.empty(), execution),
                "an attempt inside the declared budget passes the checkpoint");

        execution.setModelAttempts(3);
        assertThrows(MaxStepsExceededException.class, () -> checker.before(TokenUsageEntity.empty(), execution),
                "the checkpoint stops an execution that spent its declared step budget");
    }

    // ------------------------------------------------------------------ fixtures

    /** A checker wired exactly like the runtime does, with the scripted tokenizer. */
    private BoundaryChecker checker(ChatModel model) {
        conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).build();
        ContextUsageReporter usage = new ContextUsageReporter(tokenizer,
                new ContextEventPublisher(List.of()), 1) {
            @Override public int countInput(Execution execution, List<Message> messages) {
                return 0; // These state-machine cases script the trigger; pruning size is tested separately.
            }
        };
        DefaultModelCompacter modelCompacter = TestCompactionModels.compacter(model)
                .conversationManager(conversations).contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .usage(usage).summaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE)).build();
        // The context window is stated by each request, so the fixture only carries loop budgets.
        AgentConfig agentConfig = AgentConfig.builder().build();
        // The prune band backs the summarize band up: once summarization is closed the checkpoint
        // prunes, which these cases exercise indirectly through the execution state.
        DefaultContextPruner contextPruner = new DefaultContextPruner(usage);
        return new BoundaryChecker(agentConfig, tokenizer, conversations, contextPruner, modelCompacter, usage, null);
    }

    /** Compact model that always answers with an acceptable summary and records every request. */
    private ChatModel answeringModel() {
        return request -> {
            requests.add(request);
            return ChatResponseEntity.builder()
                    .aiMessageEntity(AiMessageEntity.builder().text(SUMMARY_JSON).build())
                    .build();
        };
    }

    /** Compact model that is unreachable: every call throws. */
    private ChatModel failingModel() {
        return request -> {
            requests.add(request);
            throw new IllegalStateException("compact model unavailable");
        };
    }

    /** A session with a leading prompt, two user turns and a marker on the second one. */
    private static Execution execution() {
        return execution(null);
    }

    /** The window the fixture request declares: a 100K input budget, the fixture trigger and N attempts. */
    private static ContextWindow window(Integer summaryAttempts) {
        return ContextWindow.builder().inputTokens(100_000)
                .compactionThreshold(MODEL_THRESHOLD).summaryAttempts(summaryAttempts).build();
    }

    /**
     * Same session, with the context window its request states: a 100K input budget, the 0.85
     * trigger of the fixture and {@code summaryAttempts} attempts per trigger window, {@code null}
     * for the framework default.
     */
    private static Execution execution(Integer summaryAttempts) {
        List<Message> messages = new ArrayList<>(List.of(
                SystemMessageEntity.builder().text("LEADING-SYSTEM-PROMPT").build(),
                UserMessageEntity.from("first user request"),
                AiMessageEntity.builder().text("first answer").build(),
                UserMessageEntity.from(HISTORY_MARKER + " second user request")));
        return Execution.builder().id("execution-1")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(messages)
                                .systemPrompt("LEADING-SYSTEM-PROMPT")
                                .contextWindow(window(summaryAttempts))
                                .build())
                        .build())
                .messages(messages).build();
    }

    /** The payload the compact model was handed (the user message of the generated request). */
    private static String payloadOf(ChatRequestEntity request) {
        return request.getMessages().getLast().text();
    }
}
