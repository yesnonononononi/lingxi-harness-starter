package com.summit.runtime.loop;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.agent.Image;
import com.summit.core.agent.ImageWindow;
import com.summit.core.conversation.CheckpointSaver;
import com.summit.core.conversation.ConversationManager;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.runtime.loop.LoopMessages;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolImage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The delivery step of tool images: one marked user turn per tool batch, and a written reason for
 * every image that did not make it.
 */
class ToolImageInjectionTest {

    private static final String MIME = "image/png";

    /** Only {@code appendMessage} is exercised; every other operation is outside this step's job. */
    private static final ConversationManager CONVERSATIONS = new ConversationManager() {
        @Override
        public void startConversation(Execution execution, Workspace workspace, McpToolScope mcpToolScope,
                                      CheckpointSaver checkpoint) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void addMessage(LoopMessages loopMessages) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Message> messages(Execution execution) {
            return execution.getMessages();
        }

        @Override
        public TokenUsageEntity tokenUsage(Execution execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void rebuildContext(String summary, Execution execution, CheckpointSaver checkpoint) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void appendSystemMessage(Execution execution, SystemMessageEntity entity) {
            execution.getMessages().add(entity);
        }

        @Override
        public void appendMessage(Execution execution, Message e) {
            execution.getMessages().add(e);
        }
    };

    @Test
    void oneTurnCarriesTheBatchImagesAndIsNotMistakenForTheUser() {
        Execution execution = execution();

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(image("a.png (10x10)", "AAAA"))),
                ToolExecuteResult.success("read").withImages(List.of(image("b.png (20x20)", "BBBB")))), CONVERSATIONS);

        assertEquals(1, execution.getMessages().size(), "one batch must not open two user turns");
        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertTrue(injected.runtimeAuthored());
        assertFalse(injected.authoredByUser());
        assertTrue(injected.getAttrs().containsKey(UserMessageEntity.TOOL_IMAGE));

        assertEquals(2, images(injected));
        assertTrue(injected.text().contains("a.png (10x10)"));
        assertTrue(injected.text().contains("b.png (20x20)"));
        assertTrue(injected.text().contains("not part of what the user wrote"));
    }

    @Test
    void aFailedResultNeverShowsHalfOfItsPayload() {
        Execution execution = execution();

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.err("boom").withImages(List.of(image("broken.png", "AAAA")))), CONVERSATIONS);

        assertTrue(execution.getMessages().isEmpty());
    }

    @Test
    void anImageTheModelAlreadySeesIsNotPaidForTwice() {
        Execution execution = execution();
        execution.getMessages().add(UserMessageEntity.from("earlier turn", List.of(Image.from("AAAA", MIME))));

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(image("again.png", "AAAA")))), CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getLast();
        assertEquals(0, images(injected));
        assertTrue(injected.text().contains("already in context"));
    }

    @Test
    void repeatedImagesInsideOneBatchAreInjectedOnce() {
        Execution execution = execution();

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(image("first.png", "AAAA"), image("same.png", "AAAA"))),
                ToolExecuteResult.success("read").withImages(List.of(image("same again.png", "AAAA")))), CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertEquals(1, images(injected));
        assertTrue(injected.text().contains("not repeated"));
    }

    @Test
    void theRoundBudgetIsSpentInCallOrderAndTheDropsAreStated() {
        Execution execution = execution();

        injection(execution, 1, true).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(image("first.png", "AAAA"), image("second.png", "BBBB")))),
                CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertEquals(1, images(injected));
        assertTrue(injected.text().contains("first.png"));
        assertTrue(injected.text().contains("second.png: over this round's limit of 1 images"));
    }

    /**
     * The per-round budget and the context window answer different questions, so one must not move the
     * other: a context that retains twenty images still delivers at most the round's limit.
     */
    @Test
    void theRoundBudgetIgnoresHowManyImagesTheContextRetains() {
        Execution execution = execution();

        injection(execution, ImageWindow.builder().maxImages(20).retainImages(20).roundInjectLimit(2).build(), true)
                .inject(execution, List.of(ToolExecuteResult.success("read")
                .withImages(List.of(image("one.png", "AAAA"), image("two.png", "BBBB"), image("three.png", "CCCC")))),
                CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertEquals(2, images(injected));
        assertTrue(injected.text().contains("three.png: over this round's limit of 2 images"), injected.text());
    }

    @Test
    void anUnreadablePayloadIsReportedInsteadOfSent() {
        Execution execution = execution();
        Image empty = Image.builder().mimeType(MIME).build();

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(ToolImage.of(empty, "gone.png")))), CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertEquals(0, images(injected));
        assertTrue(injected.text().contains("no readable payload"));
    }

    @Test
    void aModelWithoutVisionGetsTheReasonButNoPixels() {
        Execution execution = execution();

        injection(execution, 7, false).inject(execution, List.of(
                ToolExecuteResult.success("read").withImages(List.of(image("a.png", "AAAA")))), CONVERSATIONS);

        UserMessageEntity injected = (UserMessageEntity) execution.getMessages().getFirst();
        assertEquals(0, images(injected));
        assertTrue(injected.text().contains("does not accept image input"));
    }

    /**
     * The ceiling is the only thing standing between a 12MB payload and every request of the run, so
     * it is asserted from both sides: one byte over is refused, exactly at the limit is sent.
     */
    @Test
    void aPayloadOverTheCeilingIsRefusedAndOneAtTheCeilingIsSent() {
        String limit = "A".repeat((int) Image.MAX_INLINE_BASE64_LENGTH);
        String ceilingInMb = String.valueOf(Image.MAX_INLINE_BASE64_LENGTH >> 20);

        Execution oversized = execution();
        injection(oversized, 7, true).inject(oversized, List.of(ToolExecuteResult.success("read")
                .withImages(List.of(image("huge.png", limit + "A")))), CONVERSATIONS);
        UserMessageEntity refused = (UserMessageEntity) oversized.getMessages().getFirst();
        assertEquals(0, images(refused));
        assertTrue(refused.text().contains("huge.png: larger than " + ceilingInMb + "MB"), refused.text());

        Execution atLimit = execution();
        injection(atLimit, 7, true).inject(atLimit, List.of(ToolExecuteResult.success("read")
                .withImages(List.of(image("big.png", limit)))), CONVERSATIONS);
        assertEquals(1, images((UserMessageEntity) atLimit.getMessages().getFirst()));
    }

    /** The delivery step reads the request window per round, so a revision governs the next round. */
    @Test
    void aWindowRevisedBetweenRoundsGovernsTheNextDelivery() {
        Execution execution = execution();
        ToolImageInjection injection = injection(execution, 1, true);

        injection.inject(execution, List.of(ToolExecuteResult.success("read")
                .withImages(List.of(image("one.png", "AAAA"), image("two.png", "BBBB")))), CONVERSATIONS);
        assertEquals(1, images((UserMessageEntity) execution.getMessages().getLast()));

        injection(execution, 2, true).inject(execution, List.of(ToolExecuteResult.success("read")
                .withImages(List.of(image("three.png", "CCCC"), image("four.png", "DDDD")))), CONVERSATIONS);

        assertEquals(2, images((UserMessageEntity) execution.getMessages().getLast()),
                "the next delivery reads the revised per-round budget");
    }

    @Test
    void aBatchWithoutImagesTouchesNothing() {
        Execution execution = execution();

        injection(execution, 7, true).inject(execution, List.of(
                ToolExecuteResult.success("no images here")), CONVERSATIONS);

        assertTrue(execution.getMessages().isEmpty());
    }

    private static long images(UserMessageEntity message) {
        return message.getContent().stream().filter(ImageContent.class::isInstance).count();
    }

    /**
     * Declares the request's image window and builds the injection that reads it: the delivery step
     * takes its per-round budget from the window in force, never from a process-wide setting.
     */
    private static ToolImageInjection injection(Execution execution, int roundInjectLimit, boolean visionSupported) {
        return injection(execution, ImageWindow.builder().roundInjectLimit(roundInjectLimit).build(), visionSupported);
    }

    private static ToolImageInjection injection(Execution execution, ImageWindow window, boolean visionSupported) {
        execution.getAgentRequest().getContextSpec().setImageWindow(window);
        return new ToolImageInjection(visionSupported);
    }

    private static Execution execution() {
        List<Message> messages = new ArrayList<>();
        return Execution.builder().id("tool-image")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(messages)
                                .build())
                        .build())
                .messages(messages).build();
    }

    private static ToolImage image(String caption, String base64) {
        return ToolImage.of(Image.from(base64, MIME), caption);
    }
}
