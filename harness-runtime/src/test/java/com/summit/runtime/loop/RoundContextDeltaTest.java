package com.summit.runtime.loop;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.agent.Image;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.ContextCompactRequest;
import com.summit.core.conversation.CheckpointSaver;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.SystemMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.conversation.message.content.TextContent;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.InterceptorResult;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.RoundContextDelta;
import com.summit.core.tool.ToolExecuteCommand;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutionManager;
import com.summit.core.tool.ToolRegistry;
import com.summit.core.tool.ToolResultType;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.audit.DefaultTokenAuditor;
import com.summit.runtime.audit.ExecutionTokenAuditRecorder;
import com.summit.runtime.compact.DefaultCompactSummaryApplier;
import com.summit.runtime.compact.DefaultContextPruner;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RoundContextDeltaTest {

    private final DefaultTokenizer tokenizer = new DefaultTokenizer();
    private final DefaultConversationManager conversations = DefaultConversationManager.builder()
            .contextAttachmentProvider(ContextAttachmentProvider.NONE)
            .contextEventPublisher(new ContextEventPublisher(List.of()))
            .build();

    @Test
    void replacementsAdvanceMessagesGenerationAcrossConversationPrunerAndImageTrimmer() {
        Execution execution = execution(new ArrayList<>(List.of(UserMessageEntity.from("q1"))),
                AgentRequest.builder()
                        .contextSpec(ContextSpec.builder().systemPrompt("SYS").build())
                        .build());

        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);
        assertEquals(1L, execution.getMessagesGeneration());
        assertEquals(0L, execution.getContextRevision(), "first round initializes without context-changed fact");

        execution.getMessages().add(AiMessageEntity.builder()
                .toolCalls(List.of(new ToolCallRequest("call-1", "read", 0, "{}")))
                .build());
        execution.getMessages().add(ToolMessageEntity.builder().id("call-1").name("read").toolOutput("old tool result").build());
        execution.getMessages().add(AiMessageEntity.builder().text("a1").build());
        execution.getMessages().add(UserMessageEntity.from("q2"));

        DefaultContextPruner pruner = new DefaultContextPruner(
                AgentConfig.builder().build(),
                new ContextUsageReporter(tokenizer, 100_000, new ContextEventPublisher(List.of()), 1));

        assertTrue(pruner.compact(new ContextCompactRequest(execution)));
        assertEquals(2L, execution.getMessagesGeneration());

        // Pruning again when nothing changes must leave messagesGeneration untouched.
        pruner.compact(new ContextCompactRequest(execution));
        assertEquals(2L, execution.getMessagesGeneration());

        // Exceed image window to trigger ImageWindowTrimmer replacement.
        for (int i = 0; i < 3; i++) {
            execution.getMessages().add(UserMessageEntity.builder()
                    .content(List.of(
                            new TextContent("img " + i),
                            new ImageContent(Image.builder().mimeType("image/png").base64Data("AAAA").build())))
                    .build());
        }
        ImageWindowTrimmer.trim(execution, new AgentConfig.ImageWindow(1, 1));
        assertEquals(3L, execution.getMessagesGeneration());

        conversations.rebuildContext("summary", execution, CheckpointSaver.NONE);
        assertEquals(4L, execution.getMessagesGeneration());
    }

    @Test
    void loopExposesAppendedThenRewrittenDeltasAndClearsOutsideOnLoopEnd() {
        List<RoundContextDelta> observed = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        LoopInterceptor observer = new LoopInterceptor() {
            @Override
            public int order() {
                return 50;
            }

            @Override
            public InterceptorResult onLoopStart(LoopContext context) {
                assertNull(context.getRoundContextDelta(),
                        "roundContextDelta must be null before onLoopEnd (including subsequent rounds)");
                return InterceptorResult.NONE;
            }

            @Override
            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                assertNull(context.getRoundContextDelta(),
                        "roundContextDelta must stay null during pre-end hooks");
                return InterceptorResult.NONE;
            }

            @Override
            public InterceptorResult onLoopEnd(LoopContext context) {
                observed.add(context.getRoundContextDelta());
                return InterceptorResult.NONE;
            }
        };

        ToolExecutionManager tools = new ToolExecutionManager() {
            @Override
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                int turn = calls.get();
                if (turn == 1) {
                    return List.of(ToolExecuteResult.success("tool output"));
                }
                return List.of(ToolExecuteResult.success("{\"summary\":\"compacted work\"}",
                        ToolResultType.CONTEXT_COMPACT));
            }

            @Override
            public ToolRegistry toolRegistry() {
                return new ToolRegistry(List.of());
            }
        };

        ChatModel model = request -> {
            int attempt = calls.incrementAndGet();
            if (attempt <= 2) {
                return ChatResponseEntity.builder()
                        .aiMessageEntity(AiMessageEntity.builder()
                                .text("round-" + attempt)
                                .toolCalls(List.of(new ToolCallRequest("call-" + attempt, "tool", 0, "{}")))
                                .build())
                        .tokenUsage(TokenUsageEntity.of(3, 2, 1))
                        .build();
            }
            return ChatResponseEntity.builder()
                    .aiMessageEntity(AiMessageEntity.builder().text("final answer").build())
                    .tokenUsage(TokenUsageEntity.of(3, 2, 1))
                    .build();
        };

        Execution exec = execution(new ArrayList<>(List.of(UserMessageEntity.from("task"))),
                AgentRequest.builder().contextSpec(ContextSpec.builder().systemPrompt("SYS").build()).build());

        runtime(model, tools, observer).execute(exec);

        assertEquals(ExecutionState.COMPLETED, exec.getExecutionState());
        assertEquals(3, observed.size());

        // Round 1: normal tool round appended AiMessage + ToolMessage.
        RoundContextDelta round1 = observed.get(0);
        assertEquals(RoundContextDelta.Kind.APPENDED, round1.kind());
        assertTrue(round1.messagesGeneration() > 0L, "the run replaced the message list before round 1");
        assertEquals(round1.messageCount() - 2, round1.fromIndex());

        // Round 2: compaction round rebuilt context once; appendCompactRoundToTranscriptOnly must not add a replacement of its own.
        RoundContextDelta round2 = observed.get(1);
        assertEquals(RoundContextDelta.Kind.REWRITTEN, round2.kind());
        assertTrue(round2.messagesGeneration() > round1.messagesGeneration(),
                "compaction rebuilt the message list");
        assertEquals(0, round2.fromIndex());
        assertEquals(exec.getMessages().size() - 1, round2.messageCount());

        // Round 3: final assistant text appended on top of the compaction baseline.
        RoundContextDelta round3 = observed.get(2);
        assertEquals(RoundContextDelta.Kind.APPENDED, round3.kind());
        assertEquals(round2.messagesGeneration(), round3.messagesGeneration(),
                "appending must not count as a replacement");
        assertEquals(round3.messageCount() - 1, round3.fromIndex());
        assertEquals(exec.getMessages().size(), round3.messageCount());
    }

    @Test
    void roundThatHaltsWithoutModifyingMessagesReportsNoneDelta() {
        List<RoundContextDelta> observed = new ArrayList<>();
        LoopInterceptor cancellingObserver = new LoopInterceptor() {
            @Override
            public int order() {
                return 0;
            }

            @Override
            public InterceptorResult onLoopStart(LoopContext context) {
                context.getSignal().requireCancel();
                return InterceptorResult.NONE;
            }

            @Override
            public InterceptorResult onLoopEnd(LoopContext context) {
                observed.add(context.getRoundContextDelta());
                return InterceptorResult.NONE;
            }
        };

        ToolExecutionManager tools = new ToolExecutionManager() {
            @Override
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                return List.of();
            }

            @Override
            public ToolRegistry toolRegistry() {
                return new ToolRegistry(List.of());
            }
        };

        Execution exec = execution(new ArrayList<>(List.of(UserMessageEntity.from("task"))),
                AgentRequest.builder().contextSpec(ContextSpec.builder().systemPrompt("SYS").build()).build());

        runtime(request -> {
            fail("model must not be called after cancellation");
            return null;
        }, tools, cancellingObserver).execute(exec);

        assertEquals(ExecutionState.CANCELLED, exec.getExecutionState());
        assertEquals(1, observed.size());
        RoundContextDelta delta = observed.getFirst();
        assertEquals(RoundContextDelta.Kind.NONE, delta.kind());
        assertEquals(exec.getMessagesGeneration(), delta.messagesGeneration(),
                "a round that modified nothing must not advance the replacement counter");
        assertEquals(exec.getMessages().size(), delta.messageCount());
        assertEquals(delta.messageCount(), delta.fromIndex());
    }

    @Test
    void roundWithPreModelReplacementAndTailAppendReportsRewrittenAndReflectsEndInterceptorAppends() {
        List<RoundContextDelta> observed = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        LoopInterceptor trimmerAndAppender = new LoopInterceptor() {
            @Override
            public int order() {
                return -10;
            }

            @Override
            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                Execution exec = context.getLoopMessages().getExecution();
                exec.setMessages(new ArrayList<>(exec.getMessages()));
                return InterceptorResult.NONE;
            }

            @Override
            public InterceptorResult onLoopEnd(LoopContext context) {
                context.appendMessage(List.of(UserMessageEntity.from("end-note")));
                return InterceptorResult.NONE;
            }
        };

        LoopInterceptor recorder = new LoopInterceptor() {
            @Override
            public int order() {
                return 100;
            }

            @Override
            public InterceptorResult onLoopEnd(LoopContext context) {
                observed.add(context.getRoundContextDelta());
                return InterceptorResult.NONE;
            }
        };

        ToolExecutionManager tools = new ToolExecutionManager() {
            @Override
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                return List.of();
            }

            @Override
            public ToolRegistry toolRegistry() {
                return new ToolRegistry(List.of());
            }
        };

        Execution exec = execution(new ArrayList<>(List.of(UserMessageEntity.from("task"))),
                AgentRequest.builder().contextSpec(ContextSpec.builder().systemPrompt("SYS").build()).build());

        runtime(request -> {
            calls.incrementAndGet();
            return ChatResponseEntity.builder()
                    .aiMessageEntity(AiMessageEntity.builder().text("done").build())
                    .tokenUsage(TokenUsageEntity.of(3, 2, 1))
                    .build();
        }, tools, trimmerAndAppender, recorder).execute(exec);

        assertEquals(1, calls.get());
        assertEquals(1, observed.size());
        RoundContextDelta delta = observed.getFirst();
        assertEquals(RoundContextDelta.Kind.REWRITTEN, delta.kind());
        assertEquals(exec.getMessagesGeneration(), delta.messagesGeneration(),
                "the interceptor's replacement is the last write of the round");
        assertEquals(0, delta.fromIndex());
        assertEquals(exec.getMessages().size(), delta.messageCount());
    }

    private RuntimeProcessorTemplate runtime(ChatModel model, ToolExecutionManager tools,
                                           LoopInterceptor... interceptors) {
        InMemoryActiveExecutionRegistry repository = new InMemoryActiveExecutionRegistry();
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of());
        AgentConfig config = AgentConfig.builder().maxIterations(5).build();
        DefaultRuntimeLifeStyleManager lifecycle = new DefaultRuntimeLifeStyleManager(events,
                new ExecutionTokenAuditRecorder(new DefaultTokenAuditor(tokenizer, config,
                        new ToolRegistry(List.of())), events));
        List<LoopInterceptor> all = new ArrayList<>();
        all.add(new DefaultLoopInterceptor());
        all.addAll(List.of(interceptors));
        return new RuntimeProcessorTemplate(RuntimeContext.builder()
                .conversationManager(conversations)
                .compactSummaryApplier(new DefaultCompactSummaryApplier(conversations, CheckpointSaver.NONE))
                .executionRepository(repository)
                .executionControl(new DefaultExecutionController(() -> null, repository, events, lifecycle))
                .runtimeLifeStyleManager(lifecycle)
                .runtimeEventPublisher(events)
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(all))
                .runtimeBoundaryChecker(new BoundaryChecker(config, tokenizer, conversations, null, null, null, null))
                .toolExecutionManager(tools)
                .invoker(new DefaultChatModelInvoker(model))
                .usage(new ContextUsageReporter(tokenizer, 100_000, new ContextEventPublisher(List.of()), 1))
                .build());
    }

    private static Execution execution(List<Message> messages, AgentRequest request) {
        return Execution.builder()
                .id("exec-delta-1")
                .agentId("agent-1")
                .executionState(ExecutionState.CREATED)
                .agentRequest(request)
                .messages(messages)
                .tokenUsage(TokenUsageEntity.empty())
                .build();
    }
}
