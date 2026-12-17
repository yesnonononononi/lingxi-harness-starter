package com.summit.runtime.loop;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.agent.Image;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.compact.CompactSummaryApplier;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.conf.SkillConfig;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.*;
import com.summit.core.conversation.message.*;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.exception.MaxStepsExceededException;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.ModelInvoker;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.loop.*;
import com.summit.core.runtime.loop.lifestyle.RuntimeLifeStyleManager;
import com.summit.core.tool.*;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultRuntimeFactory;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.ContextListener;
import com.summit.core.runtime.AgentStreamListener;
import com.summit.core.conversation.event.AgentEventPublisher;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

class LoopRegressionTest {

    /** Listener surface for the tests that watch the run, its stream and its context at once. */
    private abstract static class AllListeners
            implements RuntimeListener, AgentStreamListener, ContextListener {
        @Override public int order() { return 0; }
    }

    /** Context surface of a listener that also watches the context; empty when it does not. */
    private static AgentEventPublisher agentEvents(RuntimeListener listener) {
        return listener instanceof AgentStreamListener streamListener
                ? new AgentEventPublisher(List.of(streamListener))
                : new AgentEventPublisher(List.of());
    }

    private static ContextEventPublisher contextEvents(RuntimeListener listener) {
        return listener instanceof ContextListener contextListener
                ? new ContextEventPublisher(List.of(contextListener))
                : new ContextEventPublisher(List.of());
    }

    private final InMemoryActiveExecutionRegistry repository = new InMemoryActiveExecutionRegistry();
    private final DefaultTokenizer tokenizer = new DefaultTokenizer();
    private final AtomicInteger transcripts = new AtomicInteger();
    private final DefaultConversationManager conversations = DefaultConversationManager.builder()
            .conversationTranscriptSink((id, ai, tools, responseId, metadata) -> transcripts.incrementAndGet())
            .contextAttachmentProvider(ContextAttachmentProvider.NONE)
            .build();

    @Test
    void failureNotificationOccursOnceAfterUsageAndRunEnd() {
        Execution execution = execution();
        List<String> notifications = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("model failed");
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onRunEnd(Execution finished) {
                notifications.add("run-end");
                return InterceptorResult.NONE;
            }
        };
        RuntimeListener listener = new AllListeners() {
            public void onContextUpdated(ContextUpdateEvent event) { notifications.add("usage"); }
            public void onExecutionError(ExecutionErrorEvent event) {
                assertEquals(ExecutionState.FAILED, execution.getExecutionState());
                assertTrue(repository.findById(execution.getId()).isEmpty());
                notifications.add("failed");
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> runtime(command -> { throw failure; }, List.of(), interceptor, 1, listener).execute(execution)));

        assertEquals(1, Collections.frequency(notifications, "failed"));
        assertEquals("failed", notifications.getLast());
        assertTrue(notifications.indexOf("usage") < notifications.indexOf("failed"));
        assertTrue(notifications.indexOf("run-end") < notifications.indexOf("failed"));
        assertTrue(notifications.lastIndexOf("usage") < notifications.indexOf("run-end"),
                "the terminal event is the last thing delivered, after every cleanup step");
        ExecutionControlSignal nextRun = repository.register(execution.getId());
        repository.unregister(nextRun);
    }

    private Execution execution() {
        List<Message> messages = List.of(UserMessageEntity.from("task"));
        return Execution.builder().id("e").agentId("a").executionState(ExecutionState.CREATED)
                .agentRequest(AgentRequest.builder().contextSpec(ContextSpec.builder().context(messages).build()).build())
                .messages(new ArrayList<>(messages)).tokenUsage(TokenUsageEntity.empty()).build();
    }

    @Test
    void requestSkillConfigurationReachesToolBatch() throws Exception {
        Execution execution = execution();
        SkillConfig skills = new SkillConfig(List.of(Path.of("skills").toAbsolutePath()));
        execution.getAgentRequest().setSkillConfig(skills);
        AtomicReference<ToolExecuteCommand> captured = new AtomicReference<>();
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                captured.set(command);
                return List.of(ToolExecuteResult.success("resource"));
            }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        AtomicInteger rounds = new AtomicInteger();
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of());
        RuntimeContext context = RuntimeContext.builder().conversationManager(conversations)
                .toolExecutionManager(tools).runtimeEventPublisher(events)
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor())))
                .runtimeBoundaryChecker(boundaryChecker(3))
                .usage(new ContextUsageReporter(tokenizer, 1_024_000, new ContextEventPublisher(List.of()), 1))
                .invoker(new DefaultChatModelInvoker(request -> response(rounds.getAndIncrement() == 0))).build();
        ExecutionControlSignal control = repository.register(execution.getId());
        try {
            assertEquals(LoopResult.Status.COMPLETED, new AgentLoopStepRunner(context).run(execution, control).status());
            assertEquals(skills.getPaths(), captured.get().skillConfig().getPaths());
        } finally {
            repository.unregister(control);
        }
    }

    @Test
    void aiMessageEventCarriesRequestMetadataThroughTheLoop() {
        Execution execution = execution();
        Map<String, Object> metadata = Map.of("turnId", "9007199254740995");
        execution.getAgentRequest().runtimeParametersOrDefault().setEventMetaData(metadata);
        AtomicReference<AgentMessageEvent> received = new AtomicReference<>();

        runtime(command -> response(false), List.of(), LoopInterceptor.NOOP, 1,
                new AllListeners() {
                    public void onAiMessage(AgentMessageEvent event) {
                        received.set(event);
                    }
                }).execute(execution);

        assertNotNull(received.get());
        assertEquals(metadata, received.get().eventMetaData());
    }
    private ChatResponseEntity response(boolean tools) {
        return ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder().text("answer")
                .toolCalls(tools ? List.of(new ToolCallRequest("c", "test", 0, "{}")) : List.of()).build())
                .tokenUsage(TokenUsageEntity.of(3, 2, 1)).build();
    }

    private RuntimeProcessorTemplate runtime(ChatModel model, List<ToolExecuteResult> results,
                                             LoopInterceptor interceptor, int maxSteps, RuntimeListener listener) {
        return runtime(model, results, interceptor, maxSteps, listener, null);
    }

    private RuntimeProcessorTemplate runtime(ChatModel model, List<ToolExecuteResult> results,
                                             LoopInterceptor interceptor, int maxSteps, RuntimeListener listener,
                                             RuntimeLifeStyleManager lifecycle) {
        LoopInterceptor framework = new DefaultLoopInterceptor();
        return runtime(model, results,
                new DefaultLoopInterceptorProcessor(List.of(framework, interceptor)), maxSteps, listener, lifecycle);
    }

    private BoundaryChecker boundaryChecker(int maxSteps) {
        return new BoundaryChecker(AgentConfig.builder().maxIterations(maxSteps).build(),
                tokenizer, conversations, null, null, null, null);
    }

    private RuntimeProcessorTemplate runtime(ChatModel model, List<ToolExecuteResult> results,
                                             LoopInterceptorProcessor interceptorProcessor, int maxSteps,
                                             RuntimeListener listener, RuntimeLifeStyleManager lifecycle) {
        return runtime(model, results, interceptorProcessor, listener, lifecycle, boundaryChecker(maxSteps));
    }

    private RuntimeProcessorTemplate runtime(ChatModel model, List<ToolExecuteResult> results,
                                             LoopInterceptorProcessor interceptorProcessor,
                                             RuntimeListener listener, RuntimeLifeStyleManager lifecycle,
                                             RuntimeBoundaryChecker checker) {
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { return results; }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        return runtimeWithTools(new DefaultChatModelInvoker(model), tools, interceptorProcessor, listener, lifecycle, checker);
    }

    private RuntimeProcessorTemplate runtimeWithTools(ModelInvoker invoker, ToolExecutionManager tools,
                                             LoopInterceptorProcessor interceptorProcessor,
                                             RuntimeListener listener, RuntimeLifeStyleManager lifecycle,
                                             RuntimeBoundaryChecker checker) {
        return runtimeWithTools(invoker, tools, interceptorProcessor, listener, lifecycle, checker, null);
    }

    private RuntimeProcessorTemplate runtimeWithTools(ModelInvoker invoker, ToolExecutionManager tools,
                                             LoopInterceptorProcessor interceptorProcessor,
                                             RuntimeListener listener, RuntimeLifeStyleManager lifecycle,
                                             RuntimeBoundaryChecker checker,
                                             AgentConfig.ToolFailurePolicy toolFailurePolicy) {
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of(listener));
        AgentEventPublisher agentEvents = agentEvents(listener);
        ContextEventPublisher contextEvents = contextEvents(listener);
        RuntimeLifeStyleManager notifications = lifecycle == null ? new DefaultRuntimeLifeStyleManager(events) : lifecycle;
        return new RuntimeProcessorTemplate(RuntimeContext.builder().conversationManager(conversations)
                .executionRepository(repository)
                .executionControl(new DefaultExecutionController(() -> null, repository, events, notifications))
                .loopInterceptorProcessor(interceptorProcessor)
                .runtimeLifeStyleManager(notifications)
                .runtimeBoundaryChecker(checker)
                .toolFailurePolicy(toolFailurePolicy)
                .usage(new ContextUsageReporter(tokenizer, 1_024_000, contextEvents, 1))
                .runtimeEventPublisher(events).agentEventPublisher(agentEvents)
                .toolExecutionManager(tools).invoker(invoker).build());
    }

    @Test
    void completionHookSuspendsCommittedReplyAndResumesFromItsSnapshot() {
        Execution execution = execution();
        AtomicInteger hooks = new AtomicInteger();
        AtomicInteger aiEvents = new AtomicInteger();
        AtomicInteger runEnds = new AtomicInteger();
        AtomicReference<LoopMessages> observedRound = new AtomicReference<>();
        AtomicReference<TokenInfo> completedUsage = new AtomicReference<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                int round = hooks.incrementAndGet();
                LoopMessages messages = context.getLoopMessages();
                Execution current = messages.getExecution();
                observedRound.set(messages);
                assertEquals(ExecutionState.RUNNING, current.getExecutionState());
                assertSame(messages.getResponse().getAiMessageEntity(), current.getAiMessage());
                assertTrue(current.getMessages().contains(current.getAiMessage()));
                assertEquals(round, aiEvents.get());
                assertEquals(round, transcripts.get());
                assertEquals(round * 3, current.getTokenUsage().getTotalTokens());
                assertEquals(round, current.getTokenUsage().getInputTokens().getCacheHitTokens());
                assertEquals(round, current.getTokenUsage().getOutputTokens().getReasoningTokens());
                assertNull(messages.getToolExecuteResults());
                Execution saved = repository.findById(current.getId()).orElseThrow();
                assertNotSame(current, saved);
                assertTrue(saved.getModelAttempts() < current.getModelAttempts(),
                        "The live reply is committed before completion; its checkpoint is saved at suspension/end");
                return round == 1 ? InterceptorResult.of(LoopResult.suspended("waiting for child"), false)
                        : InterceptorResult.NONE;
            }
            public InterceptorResult onLoopEnd(LoopContext context) {
                assertNotNull(context.getLoopMessages().getResponse(), "cleanup follows the end callback");
                return InterceptorResult.NONE;
            }
            public InterceptorResult onRunEnd(Execution finished) {
                runEnds.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };
        RuntimeListener listener = new AllListeners() {
            public void onAiMessage(AgentMessageEvent event) { aiEvents.incrementAndGet(); }
            @Override
            public void onExecutionCompleted(ExecutionCompleteEvent event) {
                completedUsage.set(event.getTokenInfo());
            }
        };

        runtime(command -> detailedResponse(), List.of(), interceptor, 2, listener).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(0, runEnds.get());
        assertNull(observedRound.get().getResponse());
        assertEquals(0, observedRound.get().getVersion());
        Execution restored = repository.findById("e").orElseThrow();
        assertEquals(ExecutionState.SUSPENDED, restored.getExecutionState());
        assertEquals(1, restored.getModelAttempts());
        assertEquals(3, restored.getTokenUsage().getTotalTokens());
        assertEquals(new TokenInfo(2, 1, 3, 1, 1), TokenInfo.from(restored.getTokenUsage()));
        runtime(command -> {
            assertTrue(command.getMessages().stream()
                    .anyMatch(message -> message instanceof AiMessageEntity ai && "answer".equals(ai.getText())));
            ChatResponseEntity next = detailedResponse();
            next.getAiMessageEntity().setText("child result accepted");
            return next;
        }, List.of(), interceptor, 2, listener).execute(restored);

        assertEquals(ExecutionState.COMPLETED, restored.getExecutionState());
        assertEquals(2, restored.getModelAttempts());
        assertEquals(2, transcripts.get(), "resume must not recommit the suspended reply");
        assertEquals(6, restored.getTokenUsage().getTotalTokens());
        assertEquals(new TokenInfo(4, 2, 6, 2, 2), completedUsage.get());
        assertEquals(1, runEnds.get());
        assertNull(observedRound.get().getResponse());
    }

    private ChatResponseEntity detailedResponse() {
        ChatResponseEntity response = response(false);
        response.setTokenUsage(new TokenUsageEntity(3, new TokenUsageEntity.InputTokens(2, 1),
                new TokenUsageEntity.OutputTokens(1, 1)));
        return response;
    }

    @ParameterizedTest
    @ValueSource(strings = {"after-model", "before-tools", "after-tools"})
    void uncommittedCancellationStillReportsReturnedModelUsage(String stage) {
        Execution execution = execution();
        AtomicReference<TokenInfo> cancelledUsage = new AtomicReference<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            private InterceptorResult stopAt(String current) {
                return stage.equals(current) ? InterceptorResult.of(LoopResult.cancelled("stop"), false)
                        : InterceptorResult.NONE;
            }
            public InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
                return stopAt("after-model");
            }
            public InterceptorResult onBeforeToolCall(LoopContext context) { return stopAt("before-tools"); }
            public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
                return stopAt("after-tools");
            }
        };
        runtime(command -> {
            ChatResponseEntity response = detailedResponse();
            response.getAiMessageEntity().setToolCalls(List.of(new ToolCallRequest("c", "test", 0, "{}")));
            return response;
        }, List.of(ToolExecuteResult.success("ok")), interceptor, 1, new RuntimeListener() {
            @Override public int order() { return 0; }
            @Override public void onExecutionCancelled(ExecutionCancelledEvent event) {
                cancelledUsage.set(event.getTokenInfo());
            }
        }).execute(execution);

        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(0, transcripts.get());
        assertFalse(execution.getMessages().stream().anyMatch(AiMessageEntity.class::isInstance));
        assertEquals(new TokenInfo(2, 1, 3, 1, 1), cancelledUsage.get());
    }

    @Test
    void uncommittedSuspensionPersistsUsageAndResumeCountsEachResponseOnce() {
        Execution execution = execution();
        AtomicInteger rounds = new AtomicInteger();
        AtomicReference<TokenInfo> completedUsage = new AtomicReference<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
                return rounds.getAndIncrement() == 0 ? InterceptorResult.of(LoopResult.suspended("wait"), false)
                        : InterceptorResult.NONE;
            }
        };
        RuntimeListener listener = new RuntimeListener() {
            @Override public int order() { return 0; }
            @Override public void onExecutionCompleted(ExecutionCompleteEvent event) {
                completedUsage.set(event.getTokenInfo());
            }
        };
        runtime(command -> detailedResponse(), List.of(), interceptor, 2, listener).execute(execution);
        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(0, transcripts.get());
        Execution restored = repository.findById(execution.getId()).orElseThrow();
        assertEquals(new TokenInfo(2, 1, 3, 1, 1), TokenInfo.from(restored.getTokenUsage()));
        assertFalse(restored.getMessages().stream().anyMatch(AiMessageEntity.class::isInstance));

        runtime(command -> detailedResponse(), List.of(), interceptor, 2, listener).execute(restored);
        assertEquals(ExecutionState.COMPLETED, restored.getExecutionState());
        assertEquals(1, transcripts.get());
        assertEquals(new TokenInfo(4, 2, 6, 2, 2), completedUsage.get());
    }

    @Test
    void toolFailureReportsReturnedModelUsageWithoutCommittingMessages() {
        Execution execution = execution();
        IllegalStateException failure = new IllegalStateException("tool failed");
        AtomicReference<TokenInfo> failedUsage = new AtomicReference<>();
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { throw failure; }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeProcessorTemplate runtime = runtimeWithTools(new DefaultChatModelInvoker(command -> {
            ChatResponseEntity response = detailedResponse();
            response.getAiMessageEntity().setToolCalls(List.of(new ToolCallRequest("c", "test", 0, "{}")));
            return response;
        }), tools, new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor())),
                new RuntimeListener() {
                    @Override public int order() { return 0; }
                    @Override public void onExecutionError(ExecutionErrorEvent event) {
                        failedUsage.set(event.getTokenInfo());
                    }
                }, null, boundaryChecker(1));

        assertSame(failure, assertThrows(IllegalStateException.class, () -> runtime.execute(execution)));
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(0, transcripts.get());
        assertFalse(execution.getMessages().stream().anyMatch(AiMessageEntity.class::isInstance));
        assertEquals(new TokenInfo(2, 1, 3, 1, 1), failedUsage.get());
    }

    @Test
    void completionHookOnlyRunsForFinalReplyAndRoundDataIsClearedBetweenToolsAndCompletion() {
        AtomicInteger rounds = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger ends = new AtomicInteger();
        AtomicInteger completions = new AtomicInteger();
        AtomicReference<LoopMessages> observed = new AtomicReference<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onLoopStart(LoopContext context) {
                starts.incrementAndGet();
                assertNull(context.getLoopMessages().getResponse());
                assertNull(context.getLoopMessages().getToolExecuteResults());
                assertEquals(0, context.getLoopMessages().getVersion());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                completions.incrementAndGet();
                assertEquals(2, starts.get());
                assertNull(context.getLoopMessages().getToolExecuteResults());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onLoopEnd(LoopContext context) {
                LoopMessages messages = context.getLoopMessages();
                observed.set(messages);
                assertNotNull(messages.getResponse());
                if (ends.incrementAndGet() == 1) assertEquals(1, messages.getToolExecuteResults().size());
                else assertNull(messages.getToolExecuteResults());
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> response(rounds.getAndIncrement() == 0), List.of(ToolExecuteResult.success("ok")),
                interceptor, 2, () -> 0).execute(execution);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, completions.get());
        assertEquals(2, ends.get());
        assertEquals(2, transcripts.get());
        assertEquals(1, execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance).count());
        assertNull(observed.get().getResponse());
        assertNull(observed.get().getToolExecuteResults());
    }

    @Test
    void suspensionRequestedAfterAiEventSkipsCompletionHookAndKeepsCommittedReply() {
        AtomicInteger hooks = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                hooks.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> response(false), List.of(), interceptor, 1, new AllListeners() {
            public void onAiMessage(AgentMessageEvent event) { repository.requireSuspend("e"); }
        }).execute(execution);
        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(0, hooks.get());
        assertEquals(1, transcripts.get());
        assertEquals(3, execution.getTokenUsage().getTotalTokens());
    }

    @Test
    void cancellationInsideCompletionHookOverridesItsSuspensionWithoutDefaultInterceptor() {
        Execution execution = execution();
        LoopInterceptorProcessor processor = new LoopInterceptorProcessor() {
            public InterceptorResult onBeforeComplete(LoopContext context) {
                context.getSignal().requireSuspend();
                context.getSignal().requireCancel();
                return InterceptorResult.of(LoopResult.suspended("waiting for child"), false);
            }
        };
        runtime(command -> response(false), List.of(), processor, 1, () -> 0, null)
                .execute(execution);
        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(1, transcripts.get());
        assertEquals(3, execution.getTokenUsage().getTotalTokens());
    }

    @Test
    void mandatoryCompletionHookFailureKeepsCommittedReplyAndClearsRoundData() {
        Execution execution = execution();
        IllegalStateException failure = new IllegalStateException("completion decision failed");
        AtomicReference<LoopMessages> observed = new AtomicReference<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public boolean catchErr() { return false; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                observed.set(context.getLoopMessages());
                throw failure;
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> runtime(command -> response(false), List.of(), interceptor, 1, () -> 0)
                        .execute(execution)));
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(1, transcripts.get());
        assertEquals(3, execution.getTokenUsage().getTotalTokens());
        assertNull(observed.get().getResponse());
    }

    @Test
    void promiseSuspensionDoesNotInvokeCompletionHook() {
        AtomicInteger hooks = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                hooks.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> response(true), List.of(ToolExecuteResult.promise("pending")),
                interceptor, 1, () -> 0).execute(execution);
        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(1, transcripts.get());
        assertEquals(0, hooks.get());
    }

    /**
     * A finish result ends the run at the end of its own round: no further model round is invoked and
     * the round that called the tool keeps its messages.
     */
    @Test
    void finishToolResultCommitsTheRoundAndEndsTheLoop() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger completions = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                completions.incrementAndGet();
                assertNotNull(context.getLoopMessages().getToolExecuteResults(),
                        "the finish round's results are still readable in the completion decision");
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> {
            calls.incrementAndGet();
            return response(true);
        }, List.of(ToolExecuteResult.finish("finished")), interceptor, 3, () -> 0).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, calls.get(), "no further model round runs after the finish round");
        assertEquals(1, completions.get());
        assertEquals(1, transcripts.get());
        assertTrue(execution.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
    }

    @Test
    void finishRoundCompletionHookCanStillHoldTheRun() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger hooks = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                hooks.incrementAndGet();
                return InterceptorResult.of(LoopResult.suspended("waiting for child agents"), false);
            }
        };
        Execution execution = execution();
        runtime(command -> {
            calls.incrementAndGet();
            return response(true);
        }, List.of(ToolExecuteResult.finish("finished")), interceptor, 3, () -> 0).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(1, calls.get());
        assertEquals(1, hooks.get());
        assertEquals(1, transcripts.get(), "the finish round is committed before the hook decides");
        assertTrue(execution.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
    }

    /** A guard decision that already terminates the run wins over a finish requested in the same round. */
    @Test
    void guardStopWinsOverAFinishRequestInTheSameRound() {
        List<ToolExecuteResult> results = List.of(ToolExecuteResult.rejected("denied"),
                ToolExecuteResult.rejected("denied"), ToolExecuteResult.finish("finished"));
        AgentConfig.ToolFailurePolicy policy = new AgentConfig.ToolFailurePolicy(
                null, new AgentConfig.ToolFailureTuning(1, 2));
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { return results; }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        Execution execution = execution();
        runtimeWithTools(new DefaultChatModelInvoker(command -> response(true)), tools,
                new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor())),
                () -> 0, null, boundaryChecker(3), policy).execute(execution);

        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(1, transcripts.get(), "the round is still recorded, with the reason it stopped");
    }

    @Test
    void replacingLifecycleNotificationsCannotSkipRequiredStateTransitions() {
        RuntimeLifeStyleManager silentObserver = new RuntimeLifeStyleManager() {
            public void onStart(Execution execution) { }
            public void onCancel(Execution execution) { }
            public void onSuspend(Execution execution) { }
            public void onComplete(Execution execution) { }
            public void onError(Execution execution, Exception error) { }
            public void onResume(Execution execution) { }
        };
        Execution execution = execution();

        runtime(command -> response(false), List.of(), LoopInterceptor.NOOP, 1,
                () -> 0, silentObserver).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertNotNull(execution.getStartAt());
        assertNotNull(execution.getCompletedAt());
    }

    @Test
    void resumesReturnedSnapshotAndKeepsBudgetAndTerminalCallback() {
        Execution execution = execution();
        ToolExecuteResult written = ToolExecuteResult.success("written");
        AtomicReference<Execution> outcome = new AtomicReference<>();
        LoopInterceptor stopAfterTools = new LoopInterceptor() {
            @Override
            public int order() {
                return 0;
            }

            public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
                repository.requireSuspend(context.getLoopMessages().getExecution().getId());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onRunEnd(Execution finished) {
                outcome.set(finished);
                return InterceptorResult.NONE;
            }
        };
        runtime(command -> response(true), List.of(written), stopAfterTools, 2, () -> 0)
                .execute(execution);
        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertNull(outcome.get());
        // The returned execution stays mutable on purpose: the lifecycle callbacks observe this very
        // list, and a caller may still append to it before resuming. A frozen list here used to make
        // ConversationManager#appendUserMessage throw on any execution that had already run once.
        List<Message> liveMessages = execution.getMessages();
        int sizeBefore = liveMessages.size();
        liveMessages.add(UserMessageEntity.from("probe"));
        assertEquals(sizeBefore + 1, liveMessages.size());
        liveMessages.remove(sizeBefore);
        assertEquals(1, execution.getModelAttempts());
        runtime(command -> response(false), List.of(), stopAfterTools, 2, () -> 0)
                .execute(execution);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(2, execution.getModelAttempts());
        assertSame(execution, outcome.get());
        assertEquals(2, transcripts.get());
    }

    /**
     * A callback that throws must not turn a successful conversation into a failed execution: the
     * processor logs it, and the interceptors registered after the failing one still run.
     */
    @Test
    void interceptorFailureIsContainedAndTheRunStillCompletes() {
        Execution execution = execution();
        AtomicInteger survived = new AtomicInteger();
        LoopInterceptor boom = new LoopInterceptor() {
            @Override
            public int order() {
                return 0;
            }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                throw new IllegalStateException("boom");
            }

            public InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
                throw new IllegalStateException("boom");
            }
        };
        LoopInterceptor survivor = new LoopInterceptor() {
            @Override
            public int order() {
                return 10;
            }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                survived.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };

        runtime(command -> response(false), List.of(),
                new DefaultLoopInterceptorProcessor(List.of(boom, survivor)), 1, () -> 0, null)
                .execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertTrue(execution.getMessages().stream().anyMatch(AiMessageEntity.class::isInstance));
        assertEquals(1, survived.get());
    }

    @Test
    void oneStepBudgetAllowsExactlyOneModelCallAndFinalUsageFlush() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();
        Execution execution = execution();
        runtime(command -> { calls.incrementAndGet(); return response(false); }, List.of(), LoopInterceptor.NOOP,
                1, new AllListeners() {
                    public void onContextUpdated(ContextUpdateEvent event) { updates.incrementAndGet(); }
                }).execute(execution);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, calls.get());
        assertEquals(2, updates.get(), "committed final round plus final lifecycle flush");
    }

    @Test
    void completionContinuationKeepsCommittedReplyAndInjectedInputThenNoneCompletes() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger hooks = new AtomicInteger();
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger runEnds = new AtomicInteger();
        AtomicReference<LoopMessages> observed = new AtomicReference<>();
        Execution execution = execution();
        LoopInterceptor reminder = new LoopInterceptor() {
            public int order() { return -600; }
            public boolean catchErr() { return false; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                observed.set(context.getLoopMessages());
                int round = hooks.incrementAndGet();
                assertEquals(ExecutionState.RUNNING, execution.getExecutionState());
                assertEquals(round, transcripts.get());
                assertEquals(round * 3, execution.getTokenUsage().getTotalTokens());
                assertEquals(0, repository.findById("e").orElseThrow().getModelAttempts());
                if (round == 1) {
                    context.appendMessage(List.of(UserMessageEntity.from("finish the checklist")));
                    return InterceptorResult.of(LoopResult.continueLoop(), false);
                }
                return InterceptorResult.NONE;
            }
            public InterceptorResult onRunEnd(Execution current) {
                assertEquals(ExecutionState.COMPLETED, current.getExecutionState());
                runEnds.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };

        runtime(command -> {
            int round = calls.incrementAndGet();
            if (round == 2) {
                assertEquals(1, command.getMessages().stream().filter(AiMessageEntity.class::isInstance).count());
                assertEquals(1, command.getMessages().stream()
                        .filter(message -> message.text().equals("finish the checklist")).count());
            }
            return response(false);
        }, List.of(), reminder, 2, new RuntimeListener() {
            @Override public int order() { return 0; }
            public void onExecutionStart(ExecutionStartEvent event) { starts.incrementAndGet(); }
        }).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(2, calls.get());
        assertEquals(2, hooks.get());
        assertEquals(2, transcripts.get());
        assertEquals(6, execution.getTokenUsage().getTotalTokens());
        assertEquals(1, starts.get());
        assertEquals(1, runEnds.get());
        assertNull(observed.get().getResponse());
        assertEquals(2, execution.getMessages().stream().filter(AiMessageEntity.class::isInstance).count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "suspend"})
    void completionControlSignalOverridesAnExplicitContinuation(String signal) {
        AtomicInteger calls = new AtomicInteger();
        Execution execution = execution();
        LoopInterceptorProcessor processor = new LoopInterceptorProcessor() {
            public InterceptorResult onBeforeComplete(LoopContext context) {
                context.getSignal().requireSuspend();
                if (signal.equals("cancel")) context.getSignal().requireCancel();
                return InterceptorResult.of(LoopResult.continueLoop(), false);
            }
        };

        runtime(command -> { calls.incrementAndGet(); return response(false); }, List.of(), processor,
                2, () -> 0, null).execute(execution);

        assertEquals(signal.equals("cancel") ? ExecutionState.CANCELLED : ExecutionState.SUSPENDED,
                execution.getExecutionState());
        assertEquals(1, calls.get());
        assertEquals(1, transcripts.get());
        assertEquals(3, execution.getTokenUsage().getTotalTokens());
    }

    @Test
    void repeatedCompletionContinuationsCannotBypassTheModelAttemptBudget() {
        AtomicInteger calls = new AtomicInteger();
        Execution execution = execution();
        LoopInterceptor reminder = new LoopInterceptor() {
            public int order() { return -600; }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                return InterceptorResult.of(LoopResult.continueLoop(), false);
            }
        };

        assertThrows(MaxStepsExceededException.class, () -> runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), reminder, 2, () -> 0).execute(execution));

        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(2, calls.get());
        assertEquals(2, transcripts.get());
        assertEquals(6, execution.getTokenUsage().getTotalTokens());
    }

    @Test
    void resumeDoesNotResetConsumedBudget() {
        Execution execution = execution();
        execution.setExecutionState(ExecutionState.SUSPENDED);
        execution.setModelAttempts(1);
        AtomicInteger calls = new AtomicInteger();
        assertThrows(MaxStepsExceededException.class,
                () -> runtime(command -> { calls.incrementAndGet(); return response(false); }, List.of(),
                        LoopInterceptor.NOOP, 1, () -> 0).execute(execution));
        assertEquals(0, calls.get());
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
    }

    @Test
    void cancelDuringPlainTextResponseWinsBeforeCommit() {
        Execution execution = execution();
        runtime(command -> { repository.requireCancel("e"); return response(false); }, List.of(),
                LoopInterceptor.NOOP, 1, () -> 0).execute(execution);
        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(0, transcripts.get());
    }

    @Test
    void blankCompactionIsCommittedAsARegularRound() {
        AtomicInteger calls = new AtomicInteger();
        Execution execution = execution();
        runtime(command -> response(calls.getAndIncrement() == 0),
                List.of(ToolExecuteResult.success(" ", ToolResultType.CONTEXT_COMPACT)),
                LoopInterceptor.NOOP, 2, () -> 0).execute(execution);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(2, transcripts.get());
        assertTrue(execution.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
    }

    /**
     * Compaction is verified on the context the model was actually served, not on the execution
     * snapshot: the live context must carry the rebuilt summary while the compact round itself is
     * kept out of it, and still recorded in the transcript.
     */
    @Test
    void successfulCompactionRecordsTranscriptWithoutKeepingCompactRoundInContext() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<List<Message>> served = new AtomicReference<>();
        Execution execution = execution();
        ChatModel model = command -> {
            served.set(command.getMessages());
            assertEquals(tokenizer.count(command.getMessages()),
                    execution.getContextTokenBaseline().usage().getTotalTokens(),
                    "the next request must use the baseline of the rebuilt live context");
            return response(calls.getAndIncrement() == 0);
        };
        runtime(model,
                List.of(ToolExecuteResult.success("{\"summary\":\"finished earlier work\"}", ToolResultType.CONTEXT_COMPACT)),
                LoopInterceptor.NOOP, 2, () -> 0).execute(execution);
        List<Message> compactedContext = served.get();
        assertEquals(2, transcripts.get());
        assertEquals(6, execution.getTokenUsage().getTotalTokens());
        assertTrue(systemTexts(compactedContext).stream().anyMatch(text -> text.contains("finished earlier work")));
        assertFalse(compactedContext.stream().anyMatch(ToolMessageEntity.class::isInstance));
        assertFalse(execution.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
    }

    @Test
    void runtimeFactoryPassesCustomSummaryApplierToTheLoopAndCallbacks() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        Execution execution = execution();
        CompactSummaryApplier applier = (raw, current) -> {
            assertSame(execution, current);
            assertEquals("business summary output", raw);
            applied.incrementAndGet();
            conversations.rebuildContext("custom rendered summary", current, CheckpointSaver.NONE);
            return true;
        };
        LoopInterceptor observer = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onLoopStart(LoopContext context) {
                assertSame(applier, context.getCompactSummaryApplier());
                return InterceptorResult.NONE;
            }
        };
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                return List.of(ToolExecuteResult.success("business summary output", ToolResultType.CONTEXT_COMPACT));
            }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of());
        RuntimeLifeStyleManager lifecycle = new DefaultRuntimeLifeStyleManager(events);
        DefaultRuntimeFactory factory = DefaultRuntimeFactory.builder()
                .agentConfig(AgentConfig.builder().build()).conversationManager(conversations)
                .compactSummaryApplier(applier).toolExecutionManager(tools).tokenizer(tokenizer)
                .runtimeEventPublisher(events).runtimeLifeStyleManager(lifecycle)
                .executionRepository(repository)
                .executionControl(new DefaultExecutionController(() -> null, repository, events, lifecycle))
                .usage(new ContextUsageReporter(tokenizer, 1_024_000, new ContextEventPublisher(List.of()), 1))
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor(), observer)))
                .boundaryChecker(boundaryChecker(2)).build();

        factory.createRuntime(new DefaultChatModelInvoker(request -> {
            if (calls.getAndIncrement() == 1) {
                assertTrue(systemTexts(request.getMessages()).stream().anyMatch(text -> text.contains("custom rendered summary")));
            }
            return response(calls.get() == 1);
        }), null, McpToolScope.EMPTY).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, applied.get());
        assertEquals(2, calls.get());
    }

    @Test
    void compactionCounterUpdatesBeforeEndAndResetsOnOrdinaryAndFinalRounds() {
        AtomicInteger rounds = new AtomicInteger();
        List<Integer> starts = new ArrayList<>();
        List<Integer> afterTools = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        List<ToolExecuteResult> results = new ArrayList<>();
        LoopInterceptor observer = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onLoopStart(LoopContext context) {
                starts.add(context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> tools) {
                afterTools.add(context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onLoopEnd(LoopContext context) {
                ends.add(context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
            public InterceptorResult onBeforeComplete(LoopContext context) {
                assertEquals(0, context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> {
            int round = rounds.getAndIncrement();
            results.clear();
            results.add(round == 2 ? ToolExecuteResult.success("ordinary result")
                    : ToolExecuteResult.success("{\"summary\":\"earlier work\"}", ToolResultType.CONTEXT_COMPACT));
            return response(round < 4);
        }, results, observer, 5, () -> 0).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(List.of(0, 1, 2, 0, 1), starts);
        assertEquals(List.of(0, 1, 2, 0), afterTools, "tool callbacks precede settlement");
        assertEquals(List.of(1, 2, 0, 1, 0), ends);
        assertEquals(5, transcripts.get());
    }

    @Test
    void uncommittedShortCircuitKeepsTheStreakButResumeStartsAtZero() {
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        AtomicInteger pauses = new AtomicInteger();
        LoopInterceptor observer = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                starts.add(context.getConsecutiveCompactTurns());
                if (context.getConsecutiveCompactTurns() == 1 && pauses.getAndIncrement() == 0)
                    return InterceptorResult.of(LoopResult.suspended("waiting for input"), false);
                return InterceptorResult.NONE;
            }
            public InterceptorResult onLoopEnd(LoopContext context) {
                ends.add(context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
        };
        Execution execution = execution();
        runtime(command -> response(true),
                List.of(ToolExecuteResult.success("{\"summary\":\"earlier work\"}", ToolResultType.CONTEXT_COMPACT)),
                observer, 3, () -> 0).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(1, execution.getModelAttempts());
        Execution restored = repository.findById(execution.getId()).orElseThrow();
        runtime(command -> response(false), List.of(), observer, 3, () -> 0).execute(restored);

        assertEquals(ExecutionState.COMPLETED, restored.getExecutionState());
        assertEquals(List.of(0, 1, 0), starts);
        assertEquals(List.of(1, 1, 0), ends);
        assertEquals(2, transcripts.get());
    }

    @Test
    void compactionLimitAndCounterAreIndependentWhenReusingOneRunner() throws Exception {
        List<Integer> ends = new ArrayList<>();
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                return List.of(ToolExecuteResult.success("{\"summary\":\"earlier work\"}", ToolResultType.CONTEXT_COMPACT));
            }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        LoopInterceptor observer = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onLoopEnd(LoopContext context) {
                ends.add(context.getConsecutiveCompactTurns());
                return InterceptorResult.NONE;
            }
        };
        AgentLoopStepRunner runner = new AgentLoopStepRunner(RuntimeContext.builder()
                .conversationManager(conversations).toolExecutionManager(tools).tokenizer(tokenizer)
                .runtimeEventPublisher(new RuntimeEventPublisher(List.of()))
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor(), observer)))
                .runtimeBoundaryChecker(boundaryChecker(10)).maxConsecutiveCompactions(2)
                .invoker(new DefaultChatModelInvoker(request -> response(true))).build());
        for (int run = 0; run < 2; run++) {
            Execution execution = execution();
            execution.setId("run-" + run);
            LoopResult result = runner.run(execution, new ExecutionControlSignal(execution.getId()));
            assertEquals(LoopResult.Status.CANCELLED, result.status());
            assertEquals(2, execution.getModelAttempts());
        }
        assertEquals(List.of(1, 2, 1, 2), ends);
        assertEquals(4, transcripts.get());
    }

    private List<String> systemTexts(List<Message> messages) {
        return messages.stream()
                .filter(SystemMessageEntity.class::isInstance)
                .map(SystemMessageEntity.class::cast)
                .map(SystemMessageEntity::getText)
                .toList();
    }

    @Test
    void mixedCompactionBatchKeepsEveryToolResult() {
        AtomicInteger calls = new AtomicInteger();
        Execution execution = execution();
        runtime(command -> {
            if (calls.getAndIncrement() > 0) return response(false);
            ChatResponseEntity response = response(true);
            response.getAiMessageEntity().setToolCalls(List.of(
                    new ToolCallRequest("a", "compact", 0, "{}"), new ToolCallRequest("b", "read", 1, "{}")));
            return response;
        }, List.of(ToolExecuteResult.success("summary", ToolResultType.CONTEXT_COMPACT), ToolExecuteResult.success("read result")),
                LoopInterceptor.NOOP, 2, () -> 0).execute(execution);
        assertEquals(2, transcripts.get());
        assertEquals(2, execution.getMessages().stream().filter(ToolMessageEntity.class::isInstance).count());
    }


    @Test
    void emptyInterceptorRegistryStillEnforcesStepBudget() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();

        assertThrows(MaxStepsExceededException.class, () -> runtime(command -> {
            calls.incrementAndGet();
            return response(true);
        }, List.of(ToolExecuteResult.success("written")), new DefaultLoopInterceptorProcessor(List.of()),
                1, () -> 0, null).execute(execution));

        assertEquals(1, calls.get());
        assertEquals(1, execution.getModelAttempts());
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(1, transcripts.get());
    }

    @Test
    void boundarySeesInputFromEveryBeforeModelCallbackBeforeTheRequestIsBuilt() {
        Execution execution = execution();
        List<String> phases = new ArrayList<>();
        LoopInterceptor first = inputAppender("first", -800, phases);
        LoopInterceptor last = inputAppender("last", Integer.MAX_VALUE, phases);
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                phases.add("boundary");
                assertEquals(0, current.getModelAttempts());
                assertTrue(current.getMessages().stream().anyMatch(message -> message.text().equals("first")));
                assertTrue(current.getMessages().stream().anyMatch(message -> message.text().equals("last")));
                conversations.appendSystemMessage(current, "checked input");
                return CheckPointResult.continueWith();
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                fail("A final plain-text response does not take the ordinary tool boundary");
                return CheckPointResult.continueWith();
            }
        };

        runtime(command -> {
            phases.add("model");
            assertEquals(1, execution.getModelAttempts());
            assertTrue(command.getMessages().stream()
                    .anyMatch(message -> message.text().equals("checked input")));
            return response(false);
        }, List.of(), new DefaultLoopInterceptorProcessor(List.of(last, new DefaultLoopInterceptor(), first)),
                () -> 0, null, checker).execute(execution);

        assertEquals(List.of("first", "last", "boundary", "model"), phases);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
    }

    @Test
    void boundaryCanRejectAppendedInputWithoutSpendingAModelAttempt() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                assertTrue(current.getMessages().stream().anyMatch(message -> message.text().equals("large input")));
                return CheckPointResult.cancelWith("input exceeds context budget");
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                fail("No tool round should be entered");
                return CheckPointResult.continueWith();
            }
        };

        runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), new DefaultLoopInterceptorProcessor(List.of(inputAppender("large input", 0, new ArrayList<>()))),
                () -> 0, null, checker).execute(execution);

        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(0, calls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void beforeModelShortCircuitDoesNotConsumeBudget() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        LoopInterceptor stop = new LoopInterceptor() {
            public int order() { return 0; }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                return InterceptorResult.of(LoopResult.suspended("waiting for input"), false);
            }
        };

        runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), stop, 1, () -> 0).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(0, calls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void cancellationRequestedByACallbackSkipsTheBoundaryAndModel() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        LoopInterceptor stop = new LoopInterceptor() {
            public int order() { return 0; }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                context.getSignal().requireCancel();
                return InterceptorResult.NONE;
            }
        };
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                fail("Stopped executions must not enter blocking compaction");
                return CheckPointResult.continueWith();
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                fail("No tool round should be entered");
                return CheckPointResult.continueWith();
            }
        };

        runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), new DefaultLoopInterceptorProcessor(List.of(stop)),
                () -> 0, null, checker).execute(execution);

        assertEquals(ExecutionState.CANCELLED, execution.getExecutionState());
        assertEquals(0, calls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void suspensionDuringTheBoundaryWinsWithoutSpendingAnAttempt() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                repository.requireSuspend(current.getId());
                return CheckPointResult.cancelWith("boundary cancellation");
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                fail("No tool round should be entered");
                return CheckPointResult.continueWith();
            }
        };

        runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), new DefaultLoopInterceptorProcessor(List.of()),
                () -> 0, null, checker).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(0, calls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void postToolBoundaryChangesAreSavedBeforeTheNextModelAttempt() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        List<String> phases = new ArrayList<>();
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                return CheckPointResult.continueWith();
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                phases.add("boundary");
                assertEquals(1, current.getModelAttempts());
                assertTrue(current.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
                conversations.appendSystemMessage(current, "checked tool round");
                return CheckPointResult.continueWith();
            }
        };
        LoopInterceptor observer = new LoopInterceptor() {
            public int order() { return 0; }

            public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
                phases.add("callback");
                return InterceptorResult.NONE;
            }
        };

        runtime(command -> {
            if (calls.getAndIncrement() == 0) return response(true);
            phases.add("next model");
            assertTrue(execution.getMessages().stream().anyMatch(message -> message.text().equals("checked tool round")));
            return response(false);
        }, List.of(ToolExecuteResult.success("written")),
                new DefaultLoopInterceptorProcessor(List.of(observer)), () -> 0, null, checker)
                .execute(execution);

        assertEquals(List.of("callback", "boundary", "next model"), phases);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(2, execution.getModelAttempts());
    }

    @Test
    void promiseRoundKeepsItsCheckpointWithoutOrdinaryPostToolCompaction() {
        Execution execution = execution();
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                return CheckPointResult.continueWith();
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                fail("A promise placeholder must remain available to the resuming application");
                return CheckPointResult.continueWith();
            }
        };

        runtime(command -> response(true), List.of(ToolExecuteResult.promise("waiting")),
                new DefaultLoopInterceptorProcessor(List.of()), () -> 0, null, checker)
                .execute(execution);

        Execution saved = repository.findById(execution.getId()).orElseThrow();
        assertEquals(ExecutionState.SUSPENDED, saved.getExecutionState());
        assertEquals(1, saved.getModelAttempts());
        assertTrue(saved.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
        assertEquals(1, transcripts.get());
    }

    @Test
    void fatalBeforeModelCallbackDoesNotConsumeAnAttempt() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("input could not be accepted");
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public boolean catchErr() { return false; }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                throw failure;
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class, () -> runtime(command -> {
            calls.incrementAndGet();
            return response(false);
        }, List.of(), interceptor, 1, () -> 0).execute(execution)));

        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(0, calls.get());
        assertEquals(0, execution.getModelAttempts());
    }

    @Test
    void postToolBoundaryFailurePropagatesOutsideTheInterceptorChain() {
        Execution execution = execution();
        AtomicInteger calls = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("tool round exceeds context budget");
        RuntimeBoundaryChecker checker = new RuntimeBoundaryChecker() {
            public CheckPointResult before(TokenUsageEntity baseline, Execution current) {
                return CheckPointResult.continueWith();
            }

            public CheckPointResult after(TokenUsageEntity baseline, Execution current) {
                throw failure;
            }
        };

        assertSame(failure, assertThrows(IllegalStateException.class, () -> runtime(command -> {
            calls.incrementAndGet();
            return response(true);
        }, List.of(ToolExecuteResult.success("written")), new DefaultLoopInterceptorProcessor(List.of(LoopInterceptor.NOOP)),
                () -> 0, null, checker).execute(execution)));

        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(failure.getMessage(), execution.getErrorMessage());
        assertEquals(1, execution.getModelAttempts());
        assertEquals(1, calls.get());
    }

    private LoopInterceptor inputAppender(String text, int order, List<String> phases) {
        return new LoopInterceptor() {
            public int order() { return order; }

            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                phases.add(text);
                context.appendMessage(List.of(UserMessageEntity.from(text)));
                return InterceptorResult.NONE;
            }
        };
    }

    @Test
    void fatalRoundEndFailureTurnsAnOtherwiseSuccessfulRoundIntoFailure() {
        Execution execution = execution();
        IllegalStateException failure = new IllegalStateException("round projection failed");

        assertSame(failure, assertThrows(IllegalStateException.class, () ->
                runtime(command -> response(false), List.of(), failingRoundEnd(failure), 1,
                        () -> 0).execute(execution)));

        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(failure.getMessage(), execution.getErrorMessage());
        assertEquals(1, transcripts.get());
        assertThrows(IllegalStateException.class, () -> repository.requireCancel(execution.getId()));
    }

    @Test
    void modelFailureKeepsItsIdentityWhenRoundEndAlsoFails() {
        Execution execution = execution();
        IllegalStateException primary = new IllegalStateException("model failed");
        IllegalStateException cleanup = new IllegalStateException("round projection failed");

        assertSame(primary, assertThrows(IllegalStateException.class, () ->
                runtime(command -> { throw primary; }, List.of(), failingRoundEnd(cleanup), 1,
                        () -> 0).execute(execution)));

        assertArrayEquals(new Throwable[] { cleanup }, primary.getSuppressed());
        assertEquals(ExecutionState.FAILED, execution.getExecutionState());
        assertEquals(primary.getMessage(), execution.getErrorMessage());
        assertThrows(IllegalStateException.class, () -> repository.requireCancel(execution.getId()));
    }

    @Test
    void checkedModelFailureRetainsTheSuppressedRoundEndFailure() {
        Execution execution = execution();
        Exception primary = new Exception("checked model failure");
        IllegalStateException cleanup = new IllegalStateException("round projection failed");

        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { return List.of(); }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                runtimeWithTools(command -> { throw primary; }, tools,
                        new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor(), failingRoundEnd(cleanup))),
                        () -> 0, null, boundaryChecker(1)).execute(execution));

        assertSame(primary, thrown.getCause());
        assertArrayEquals(new Throwable[] { cleanup }, primary.getSuppressed());
        assertEquals(primary.getMessage(), execution.getErrorMessage());
    }

    @Test
    void containedRoundEndFailureStillNotifiesTheNextInterceptor() {
        Execution execution = execution();
        AtomicInteger notified = new AtomicInteger();
        LoopInterceptor failing = new LoopInterceptor() {
            public int order() { return 0; }

            public InterceptorResult onLoopEnd(LoopContext context) {
                throw new IllegalStateException("optional observer failed");
            }
        };
        LoopInterceptor following = new LoopInterceptor() {
            public int order() { return 10; }

            public InterceptorResult onLoopEnd(LoopContext context) {
                notified.incrementAndGet();
                return InterceptorResult.NONE;
            }
        };

        runtime(command -> response(false), List.of(),
                new DefaultLoopInterceptorProcessor(List.of(failing, following)), 1,
                () -> 0, null).execute(execution);

        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, notified.get());
    }

    @Test
    void fatalRunEndFailureCannotChangeTheCommittedSuccessOrReturnValue() {
        Execution execution = execution();
        AtomicInteger notified = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public boolean catchErr() { return false; }

            public InterceptorResult onRunEnd(Execution finished) {
                notified.incrementAndGet();
                assertEquals(ExecutionState.COMPLETED, finished.getExecutionState());
                assertThrows(IllegalStateException.class, () -> repository.requireCancel(finished.getId()));
                throw new IllegalStateException("terminal observer failed");
            }
        };

        Execution returned = runtime(command -> response(false), List.of(), interceptor, 1,
                () -> 0).execute(execution);

        assertSame(execution, returned);
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
        assertEquals(1, notified.get());
    }

    @Test
    void fatalRunEndFailureCannotReplaceTheOriginalExecutionFailure() {
        Execution execution = execution();
        IllegalStateException primary = new IllegalStateException("model failed");
        AtomicInteger notified = new AtomicInteger();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public boolean catchErr() { return false; }

            public InterceptorResult onRunEnd(Execution finished) {
                notified.incrementAndGet();
                assertEquals(ExecutionState.FAILED, finished.getExecutionState());
                assertThrows(IllegalStateException.class, () -> repository.requireCancel(finished.getId()));
                throw new IllegalStateException("terminal observer failed");
            }
        };

        assertSame(primary, assertThrows(IllegalStateException.class, () ->
                runtime(command -> { throw primary; }, List.of(), interceptor, 1,
                        () -> 0).execute(execution)));

        assertEquals(primary.getMessage(), execution.getErrorMessage());
        assertEquals(1, notified.get());
    }

    private LoopInterceptor failingRoundEnd(IllegalStateException failure) {
        return new LoopInterceptor() {
            public int order() { return 0; }
            public boolean catchErr() { return false; }

            public InterceptorResult onLoopEnd(LoopContext context) {
                throw failure;
            }
        };
    }

    @Test
    void snapshotsDoNotChangeWithLiveExecutionOrRestoredCopies() {
        Execution execution = execution();
        repository.save(execution);
        execution.getMessages().add(UserMessageEntity.from("uncommitted"));
        Execution restored = repository.findById("e").orElseThrow();
        assertEquals(1, restored.getMessages().size());
        restored.getMessages().clear();
        assertEquals(1, repository.findById("e").orElseThrow().getMessages().size());
    }

    @Test
    void completionNotificationWaitsForTheSnapshotCommit() {
        Execution execution = execution();
        List<String> delivered = new ArrayList<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onRunEnd(Execution finished) {
                delivered.add("run-end");
                return InterceptorResult.NONE;
            }
        };
        RuntimeListener listener = new RuntimeListener() {
            @Override public int order() { return 0; }
            public void onExecutionCompleted(ExecutionCompleteEvent event) { delivered.add("completed"); }
        };
        DeferredRuntime deferred = deferredRuntime(command -> response(false), interceptor, listener);

        deferred.template().execute(execution);

        assertEquals(List.of("run-end"), delivered, "the terminal event waits for the snapshot commit");
        deferred.repository().commit();
        assertEquals(List.of("run-end", "completed"), delivered);
    }

    @Test
    void failureNotificationWaitsForTheSnapshotCommitAndStillFollowsRunEnd() {
        Execution execution = execution();
        List<String> delivered = new ArrayList<>();
        LoopInterceptor interceptor = new LoopInterceptor() {
            public int order() { return 0; }
            public InterceptorResult onRunEnd(Execution finished) {
                delivered.add("run-end");
                return InterceptorResult.NONE;
            }
        };
        RuntimeListener listener = new RuntimeListener() {
            @Override public int order() { return 0; }
            public void onExecutionError(ExecutionErrorEvent event) { delivered.add("failed"); }
        };
        DeferredRuntime deferred = deferredRuntime(command -> {
            throw new IllegalStateException("model failed");
        }, interceptor, listener);

        assertThrows(IllegalStateException.class, () -> deferred.template().execute(execution));

        assertEquals(List.of("run-end"), delivered, "the failure event waits for the snapshot commit");
        deferred.repository().commit();
        assertEquals(List.of("run-end", "failed"), delivered);
    }

    private record DeferredRuntime(RuntimeProcessorTemplate template, DeferredCommitRepository repository) { }
    @Test
    void repeatedToolFailureStopsTheRunAsCancelledAfterCommittingTheOffendingRound() {
        Execution execution = execution();
        List<String> cancelled = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) {
                ToolExecuteResult failed = ToolExecuteResult.err("boom");
                failed.setToolName("test");
                return List.of(failed);
            }

            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeListener listener = new AllListeners() {
            public void onExecutionCancelled(ExecutionCancelledEvent event) {
                cancelled.add("cancelled");
                reasons.add(event.getReason());
            }

            public void onExecutionError(ExecutionErrorEvent event) { cancelled.add("failed"); }
        };
        RuntimeProcessorTemplate template = runtimeWithTools(new DefaultChatModelInvoker(request -> response(true)),
                tools, new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor())), listener,
                null, boundaryChecker(20), new AgentConfig.ToolFailurePolicy(
                        new AgentConfig.ToolFailureTuning(1, 2), new AgentConfig.ToolFailureTuning(2, 3)));

        Execution returned = template.execute(execution);

        assertEquals(ExecutionState.CANCELLED, returned.getExecutionState(),
                "the stop is a cancellation, the same outcome an exhausted compaction streak produces");
        assertNull(returned.getErrorMessage(), "a cancellation carries no failure message");
        assertTrue(returned.getCancellationReason().contains("consecutive times"),
                "the snapshot says why it stopped: " + returned.getCancellationReason());
        assertEquals(List.of("cancelled"), cancelled, "cancelled is announced, failure is not");
        assertEquals(1, reasons.size());
        assertTrue(reasons.getFirst().contains("consecutive times"),
                "the terminal event carries the same reason as the snapshot");
        assertEquals(2, transcripts.get(), "both the warning round and the terminating round are committed");

        ToolMessageEntity lastToolResult = (ToolMessageEntity) returned.getMessages().stream()
                .filter(ToolMessageEntity.class::isInstance).reduce((first, second) -> second).orElseThrow();
        assertEquals("test", lastToolResult.getName());
        assertTrue(lastToolResult.getToolOutput().contains("terminated"),
                "the model sees why its last attempt ended the run");
    }

    /**
     * A tool result carrying images reaches the model as a user turn right after the tool batch.
     *
     * <p>No provider lets a tool message hold pixels, so the position — after the batch, before the
     * next model call — is the only place the image can be delivered without breaking the tool-call
     * pairing. The turn is marked as runtime-authored so nobody mistakes it for something the user
     * said.
     */
    @Test
    void toolRoundImagesArriveAsAUserTurnRightAfterTheToolBatch() {
        Image picture = Image.from("iVBORw0KGgo=", "image/png");
        Execution execution = execution();
        AtomicInteger rounds = new AtomicInteger();

        runtime(command -> response(rounds.getAndIncrement() == 0), List.of(ToolExecuteResult.success("captured")
                .withImages(List.of(ToolImage.of(picture, "screenshot")))),
                LoopInterceptor.NOOP, 4, () -> 0).execute(execution);

        List<Message> messages = execution.getMessages();
        int toolIndex = lastIndexOf(messages, ToolMessageEntity.class);
        UserMessageEntity injected = messages.stream()
                .filter(UserMessageEntity.class::isInstance).map(UserMessageEntity.class::cast)
                .filter(user -> user.getAttrs().containsKey(UserMessageEntity.TOOL_IMAGE))
                .reduce((first, second) -> second).orElseThrow();

        assertEquals(toolIndex + 1, messages.indexOf(injected),
                "the image turn must sit directly behind the tool batch: " + messages);
        assertTrue(injected.runtimeAuthored(), "the runtime wrote it, the user did not");
        assertFalse(injected.authoredByUser());
        assertTrue(injected.text().contains("screenshot"), injected.text());
        assertEquals(List.of(picture), imagesOf(injected), "the model must get the very bytes the tool produced");
    }

    /** A reply without tool calls has nothing to deliver, so no empty image turn is invented. */
    @Test
    void aPlainReplyInjectsNoImageTurn() {
        Execution execution = execution();

        runtime(command -> response(false), List.of(), LoopInterceptor.NOOP, 4, () -> 0).execute(execution);

        assertTrue(execution.getMessages().stream()
                        .filter(UserMessageEntity.class::isInstance).map(UserMessageEntity.class::cast)
                        .noneMatch(user -> user.getAttrs().containsKey(UserMessageEntity.TOOL_IMAGE)),
                "nothing was produced, so nothing may be announced: " + execution.getMessages());
    }

    /** A suspended tool round keeps its images: the snapshot the caller resumes from carries them. */
    @Test
    void aPromiseRoundDeliversItsImagesBeforeSuspending() {
        Image picture = Image.from("iVBORw0KGgo=", "image/png");
        Execution execution = execution();

        runtime(command -> response(true), List.of(ToolExecuteResult.promise("pending")
                .withImages(List.of(ToolImage.of(picture, "screenshot")))),
                LoopInterceptor.NOOP, 1, () -> 0).execute(execution);

        assertEquals(ExecutionState.SUSPENDED, execution.getExecutionState());
        assertEquals(List.of(picture), execution.getMessages().stream()
                        .filter(UserMessageEntity.class::isInstance).map(UserMessageEntity.class::cast)
                        .filter(user -> user.getAttrs().containsKey(UserMessageEntity.TOOL_IMAGE))
                        .flatMap(user -> imagesOf(user).stream()).toList(),
                "the image must already be in the suspended context");
    }

    private static int lastIndexOf(List<Message> messages, Class<? extends Message> type) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (type.isInstance(messages.get(index))) return index;
        }
        fail("no " + type.getSimpleName() + " in " + messages);
        return -1;
    }

    private static List<Image> imagesOf(UserMessageEntity message) {
        return message.getContent().stream()
                .filter(ImageContent.class::isInstance).map(ImageContent.class::cast)
                .map(ImageContent::getImage).toList();
    }

    /**
     * A compaction round swaps the context out from under the messages it records, so it commits to
     * the transcript only and must never carry an image turn: that turn would be lost with the view it
     * was appended to. This guards the ordering — moving the commit ahead of the compaction check would
     * make the image disappear silently, which is the one place in the chain where nothing is reported.
     */
    @Test
    void aCompactionRoundDoesNotInjectImages() {
        AtomicInteger calls = new AtomicInteger();
        Execution execution = execution();

        runtime(command -> response(calls.getAndIncrement() == 0),
                List.of(ToolExecuteResult.success("{\"summary\":\"finished earlier work\"}", ToolResultType.CONTEXT_COMPACT)
                        .withImages(List.of(ToolImage.of(Image.from("iVBORw0KGgo=", "image/png"), "chart")))),
                LoopInterceptor.NOOP, 2, () -> 0).execute(execution);

        assertTrue(execution.getMessages().stream()
                        .filter(UserMessageEntity.class::isInstance).map(UserMessageEntity.class::cast)
                        .noneMatch(user -> user.getAttrs().containsKey(UserMessageEntity.TOOL_IMAGE)),
                "a compaction round keeps no round messages: " + execution.getMessages());
    }

    /**
     * Same fixture as the other tests, except the repository keeps after-commit notifications until    /**
     * Same fixture as the other tests, except the repository keeps after-commit notifications until
     * {@link DeferredCommitRepository#commit()} — which is what a transactional repository does.
     */
    private DeferredRuntime deferredRuntime(ChatModel model, LoopInterceptor interceptor, RuntimeListener listener) {
        DeferredCommitRepository deferred = new DeferredCommitRepository(repository);
        RuntimeEventPublisher events = new RuntimeEventPublisher(List.of(listener));
        ContextEventPublisher contextEvents = contextEvents(listener);
        RuntimeLifeStyleManager notifications = new DefaultRuntimeLifeStyleManager(events);
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { return List.of(); }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeProcessorTemplate template = new RuntimeProcessorTemplate(RuntimeContext.builder()
                .conversationManager(conversations)
                .executionRepository(deferred)
                .executionControl(new DefaultExecutionController(() -> null, deferred, events, notifications))
                .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(
                        List.of(new DefaultLoopInterceptor(), interceptor)))
                .runtimeLifeStyleManager(notifications)
                .runtimeBoundaryChecker(boundaryChecker(1))
                .usage(new ContextUsageReporter(tokenizer, 1_024_000, contextEvents, 1))
                .runtimeEventPublisher(events).toolExecutionManager(tools)
                .invoker(new DefaultChatModelInvoker(model)).build());
        return new DeferredRuntime(template, deferred);
    }

    /** Repository whose after-commit notifications run only when the test commits. */
    private static final class DeferredCommitRepository implements ExecutionRepository {
        private final ExecutionRepository delegate;
        private final List<Runnable> pending = new ArrayList<>();

        DeferredCommitRepository(ExecutionRepository delegate) { this.delegate = delegate; }

        @Override public void save(Execution execution) { delegate.save(execution); }
        @Override public Optional<Execution> findById(String executionId) { return delegate.findById(executionId); }
        @Override public ExecutionControlSignal register(String executionId) { return delegate.register(executionId); }
        @Override public void unregister(ExecutionControlSignal signal) { delegate.unregister(signal); }
        @Override public void requireSuspend(String executionId) { delegate.requireSuspend(executionId); }
        @Override public void requireCancel(String executionId) { delegate.requireCancel(executionId); }
        @Override public void afterCommit(Runnable notification) { pending.add(notification); }

        void commit() {
            List<Runnable> committed = List.copyOf(pending);
            pending.clear();
            committed.forEach(Runnable::run);
        }
    }
}
