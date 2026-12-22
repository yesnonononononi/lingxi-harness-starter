package com.summit.runtime;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ConversationTranscriptSink;
import com.summit.core.conversation.api.ResponseIdGenerator;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.*;
import com.summit.core.conversation.message.*;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.streaming.StreamingHandler;
import com.summit.core.runtime.RuntimeEnvironment;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.LoopResult;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.*;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultRuntimeFactory;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.*;
import com.summit.runtime.loop.control.InMemoryActiveExecutionRegistry;
import com.summit.runtime.model.invoker.DefaultChatModelInvoker;
import com.summit.runtime.model.ModelRequestFactory;
import com.summit.runtime.model.StreamingModelResponseBehaveDecider;
import com.summit.runtime.tool.DefaultToolExecutionManager;
import com.summit.runtime.tool.ToolPhaseStubs;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import com.summit.core.runtime.AgentStreamListener;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.agent.ToolSpec;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ResponseIdentityPropagationTest {
    private static final Map<String, Object> METADATA = Map.of("turnId", "turn-1");
    private static final StreamingHandler TRANSPORT = new StreamingHandler() {
        public void cancel() { }
        public boolean isCancelled() { return false; }
    };

    @Test
    void runtimeFactoryPassesTheConfiguredGeneratorToTheExecution() {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("ok"), List.of())) {
            RuntimeEventPublisher publisher = fixture.context.getRuntimeEventPublisher();
            InMemoryActiveExecutionRegistry repository = new InMemoryActiveExecutionRegistry();
            DefaultRuntimeLifecycleManager lifecycle = new DefaultRuntimeLifecycleManager(publisher);
            DefaultTokenizer tokenizer = new DefaultTokenizer();
            DefaultRuntimeFactory factory = DefaultRuntimeFactory.builder()
                    .responseIdGenerator(previous -> previous == null ? "2000" : "2001")
                    .agentConfig(AgentConfig.builder().maxIterations(4).build())
                    .conversationManager(fixture.context.getConversationManager())
                    .toolExecutionManager(fixture.tools).runtimeEventPublisher(publisher)
                    .runtimeLifecycleManager(lifecycle).executionRepository(repository)
                    .executionControl(new DefaultExecutionController(() -> null, repository, publisher, lifecycle))
                    .loopInterceptorProcessor(fixture.context.getLoopInterceptorProcessor())
                    .boundaryChecker(fixture.context.getRuntimeBoundaryChecker()).tokenizer(tokenizer)
                    .usage(new ContextUsageReporter(tokenizer, new ContextEventPublisher(List.of()), 5)).build();
            fixture.execution.setExecutionState(ExecutionState.CREATED);

            factory.createRuntime(fixture.context.getInvoker(), workspace(), McpToolScope.EMPTY)
                    .execute(fixture.execution);

            assertEquals(ExecutionState.COMPLETED, fixture.execution.getExecutionState());
            assertEquals(List.of("2000", "2001"), fixture.rounds);
            assertEquals("2001", fixture.execution.getLastResponseId());
        }
    }

    @Test
    void loopUsesTheConfiguredGeneratorAndSuppliesThePreviousInvocationId() throws Exception {
        List<String> lowerBounds = new ArrayList<>();
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("ok"), List.of(), previous -> {
            lowerBounds.add(previous);
            return previous == null ? "1000" : Long.toString(Long.parseLong(previous) + 1);
        })) {
            assertEquals(LoopResult.Status.COMPLETED, fixture.run().status());
            assertEquals(Arrays.asList(null, "1000"), lowerBounds);
            assertEquals(List.of("1000", "1001"), fixture.rounds);
        }
    }

    @Test
    void streamedEventsAndCompletedResponseShareTheRuntimeIdentity() {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("ok"), List.of())) {
            fixture.execution.setStreaming(true);
            String responseId = "1234567890123456789";
            ModelChatCommand command = new ModelRequestFactory(fixture.context)
                    .build(fixture.execution, List.of("test"), responseId, null);
            StreamingModelResponseBehaveDecider handler = assertInstanceOf(
                    StreamingModelResponseBehaveDecider.class, command.streamingChatResponseHandler());
            handler.onPartialThinking("reason", TRANSPORT);
            handler.onPartialResponse("answer", TRANSPORT);
            ChatResponseEntity response = response(false);
            handler.onFinalResponse(response);

            assertEquals(List.of(responseId, responseId, responseId), fixture.events.streamedIds);
            assertSame(response, handler.getStreamingResponseContext().future().join());
            assertEquals(responseId, response.getResponseId());
            assertEquals("provider-response", response.getMeta().getId());
        }
    }

    @Test
    void eachModelInvocationHasItsOwnIdentityAcrossEventsToolsAndTranscript() throws Exception {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("ok"), List.of())) {
            assertEquals(LoopResult.Status.COMPLETED, fixture.run().status());
            assertEquals(2, fixture.events.messages.size());
            String first = fixture.events.messages.getFirst().getResponseId();
            String second = fixture.events.messages.getLast().getResponseId();
            assertNotNull(first);
            assertNotNull(second);
            assertNotEquals(first, second);
            assertTrue(Long.parseLong(second) > Long.parseLong(first));
            assertEquals(second, fixture.execution.getLastResponseId());
            assertEquals(List.of(first, second), fixture.rounds);
            assertEquals(first, fixture.policyExecutions.getFirst().getResponseId());
            assertEquals(first, fixture.events.starts.getFirst().getResponseId());
            assertEquals(first, fixture.events.ends.getFirst().getResponseId());
            assertEquals("call-1", fixture.events.starts.getFirst().getRequestId());
            assertEquals("call-1", fixture.events.ends.getFirst().getRequestId());
        }
    }

    @Test
    void promisedToolKeepsItsOriginIdentityWhenTheLoopStartsAnotherInvocation() throws Exception {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("unused"),
                List.of(ToolPhaseStubs.before(0, call -> ToolExecuteResult.promise("waiting"))))) {
            assertEquals(LoopResult.Status.SUSPENDED, fixture.run().status());
            String original = fixture.events.messages.getFirst().getResponseId();
            ToolExecution promised = fixture.policyExecutions.getFirst();
            assertNotNull(original);
            assertEquals(original, promised.getResponseId());
            assertEquals(original, fixture.rounds.getFirst());
            assertEquals(original, fixture.events.ends.getFirst().getResponseId());
            assertEquals(ToolCallStatus.PROMISED, fixture.events.ends.getFirst().resultStatus());

            assertEquals(LoopResult.Status.COMPLETED, fixture.run().status());
            String resumed = fixture.events.messages.getLast().getResponseId();
            assertNotEquals(original, resumed);
            assertTrue(Long.parseLong(resumed) > Long.parseLong(original));
            assertEquals(List.of(original, resumed), fixture.rounds);
            assertEquals(original, promised.getResponseId());
        }
    }

    @Test
    void compactionRoundRetainsItsIdentityInTheTranscript() throws Exception {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success(
                "{\"summary\":\"finished earlier work\"}", ToolResultType.CONTEXT_COMPACT), List.of())) {
            assertEquals(LoopResult.Status.COMPLETED, fixture.run().status());
            List<String> identities = fixture.events.messages.stream().map(AgentMessageEvent::getResponseId).toList();
            assertEquals(2, identities.size());
            assertNotNull(identities.getFirst());
            assertTrue(Long.parseLong(identities.getLast()) > Long.parseLong(identities.getFirst()));
            assertEquals(identities, fixture.rounds);
            assertFalse(fixture.execution.getMessages().stream().anyMatch(ToolMessageEntity.class::isInstance));
        }
    }

    @Test
    void concurrentBatchesKeepIdentityOnSuccessFailureAndRejection() {
        try (Fixture fixture = new Fixture(ToolExecuteResult.success("ok"), List.of())) {
            String first = "1234567890123456789";
            String second = "1234567890123456790";
            CompletableFuture<Void> one = CompletableFuture.runAsync(() -> fixture.tools.execute(command("first", first)));
            CompletableFuture<Void> two = CompletableFuture.runAsync(() -> fixture.tools.execute(command("second", second)));
            CompletableFuture.allOf(one, two).join();

            assertEquals(6, fixture.events.ends.size());
            assertEquals(4, fixture.policyExecutions.size());
            Map<String, String> expected = Map.of("first", first, "second", second);
            for (ToolExecution call : fixture.policyExecutions) {
                assertEquals(expected.get(call.getExecutionId()), call.getResponseId());
            }
            for (ToolCallStartEvent event : fixture.events.starts) {
                assertEquals(expected.get(event.executionId()), event.getResponseId());
            }
            for (ToolCallEndEvent event : fixture.events.ends) {
                assertEquals(expected.get(event.executionId()), event.getResponseId());
            }
            assertEquals(2, fixture.events.ends.stream().filter(event -> event.resultStatus() == ToolCallStatus.FAILED).count());
            assertEquals(2, fixture.events.ends.stream().filter(event -> event.resultStatus() == ToolCallStatus.REJECTED).count());
        }
    }

    @Test
    void responseIdentityReachesTheTranscriptSink() {
        AtomicReference<String> responseId = new AtomicReference<>();
        ConversationTranscriptSink sink = (id, ai, tools, response, metadata) -> responseId.set(response);
        String expected = "1234567890123456789";

        sink.appendRound("identity", AiMessageEntity.builder().text("answer").build(), List.of(), expected, METADATA);

        assertEquals(expected, responseId.get());
    }

    private static ChatResponseEntity response(boolean tools) {
        return ChatResponseEntity.builder().aiMessageEntity(AiMessageEntity.builder().text("answer")
                .toolCalls(tools ? List.of(new ToolCallRequest("call-1", "test", 0, "{}")) : List.of()).build())
                .meta(ChatResponseEntity.Meta.builder().id("provider-response").build())
                .tokenUsage(TokenUsageEntity.of(3, 2, 1)).build();
    }

    private static ToolExecuteCommand command(String executionId, String responseId) {
        return ToolExecuteCommand.builder()
                .requests(List.of(new ToolCallRequest(executionId + "-ok", "test", 0, "{}"),
                new ToolCallRequest(executionId + "-fail", "test", 1, "fail"),
                new ToolCallRequest(executionId + "-missing", "missing", 2, "{}")))
                .executionId(executionId)
                .workspace(workspace())
                .attributes(Map.of())
                .eventMetaData(METADATA)
                .toolSpec(ToolSpec.builder().toolList(List.of("test")).build())
                .responseId(responseId)
                .build();
    }

    private static Workspace workspace() {
        return new Workspace() {
            public String id() { return "workspace"; }
            public RuntimeEnvironment runtimeEnvironment() { return null; }
            public String workDir() { return "."; }
            public Path resolve(String path) { return Path.of(path); }
        };
    }

    private static final class Fixture implements AutoCloseable {
        private final Capture events = new Capture();
        private final List<String> rounds = new ArrayList<>();
        private final List<ToolExecution> policyExecutions = new CopyOnWriteArrayList<>();
        private final DefaultToolExecutionManager tools;
        private final RuntimeContext context;
        private final Execution execution;

        private Fixture(ToolExecuteResult result, List<LoopInterceptor> interceptors) {
            this(result, interceptors, null);
        }

        private Fixture(ToolExecuteResult result, List<LoopInterceptor> interceptors, ResponseIdGenerator generator) {
            List<Message> messages = List.of(UserMessageEntity.from("task"));
            AgentRequest request = AgentRequest.builder()
                    .contextSpec(ContextSpec.builder()
                            .context(messages)
                            .build())
                    .toolSpec(com.summit.core.agent.ToolSpec.builder().toolList(List.of("test")).build()).build();
            request.runtimeParametersOrDefault().setEventMetaData(METADATA);
            execution = Execution.builder().id("execution-1").agentId("agent-1").agentRequest(request)
                    .messages(new ArrayList<>(messages)).tokenUsage(TokenUsageEntity.empty()).build();
            ConversationTranscriptSink sink = new ConversationTranscriptSink() {
                public void appendRound(String id, AiMessageEntity ai, List<ToolMessageEntity> toolMessages) {
                    fail("The response-aware overload must be used");
                }
                public void appendRound(String id, AiMessageEntity ai, List<ToolMessageEntity> toolMessages,
                                        String responseId, Map<String, Object> metadata) {
                    assertEquals(METADATA, metadata);
                    rounds.add(responseId);
                }
            };
            DefaultConversationManager conversations = DefaultConversationManager.builder()
                    .conversationTranscriptSink(sink)
                    .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                    .build();
            RuntimeEventPublisher publisher = new RuntimeEventPublisher(List.of(events));
            AgentEventPublisher agentPublisher = new AgentEventPublisher(List.of(events));
            ToolDefinition<?> definition = ToolDefinition.builder().id("test").name("test").timeout(0L)
                    .maxOutput(1000).concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false).executor(call -> {
                        if ("fail".equals(call.getArgs())) throw new IllegalStateException("tool failed");
                        return result;
                    }).build();
            List<LoopInterceptor> chain = new ArrayList<>();
            chain.add(ToolPhaseStubs.before(0, call -> {
                policyExecutions.add(call);
                return null;
            }));
            chain.addAll(interceptors);
            tools = new DefaultToolExecutionManager(ToolExecutionContext.builder()
                    .toolRegistry(new ToolRegistry(List.of(definition))).runtimeEventPublisher(publisher).build(),
                    new DefaultLoopInterceptorProcessor(chain));
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<String> completedResponseId = new AtomicReference<>();
            DefaultChatModelInvoker invoker = new DefaultChatModelInvoker(
                    modelRequest -> response(calls.getAndIncrement() == 0));
            context = RuntimeContext.builder().conversationManager(conversations).workspace(workspace())
                    .tokenizer(new DefaultTokenizer())
                    .responseIdGenerator(generator)
                    .runtimeEventPublisher(publisher).agentEventPublisher(agentPublisher)
                    .toolExecutionManager(tools)
                    .loopInterceptorProcessor(new DefaultLoopInterceptorProcessor(List.of(new DefaultLoopInterceptor())))
                    .runtimeBoundaryChecker(new BoundaryChecker(AgentConfig.builder().maxIterations(4).build(),
                            new DefaultTokenizer(), conversations, null, null, null, null))
                    .invoker(commands -> {
                        assertEquals(completedResponseId.get(), execution.getLastResponseId(),
                                "The loop must not allocate an attempt before the invoker consumes its command");
                        ChatResponseEntity answer = invoker.invoke(commands);
                        completedResponseId.set(answer.getResponseId());
                        return answer;
                    }).build();
        }

        private LoopResult run() throws Exception {
            return new AgentLoopStepRunner(context).run(execution, new ExecutionControlSignal(execution.getId()));
        }

        public void close() { tools.close(); }
    }

    private static final class Capture implements RuntimeListener, AgentStreamListener {
        @Override public int order() { return 0; }
        private final List<String> streamedIds = new ArrayList<>();
        private final List<AgentMessageEvent> messages = new CopyOnWriteArrayList<>();
        private final List<ToolCallStartEvent> starts = new CopyOnWriteArrayList<>();
        private final List<ToolCallEndEvent> ends = new CopyOnWriteArrayList<>();
        public void onPartialThinking(AgentPartialThinkingEvent event) { streamedIds.add(event.responseId()); }
        public void onPartialText(AgentPartialTextEvent event) { streamedIds.add(event.responseId()); }
        public void onCompleteText(AgentCompleteTextEvent event) { streamedIds.add(event.responseId()); }
        public void onAiMessage(AgentMessageEvent event) { messages.add(event); }
        public void onToolCall(ToolCallStartEvent event) { starts.add(event); }
        public void onToolCallOutput(ToolCallEndEvent event) { ends.add(event); }
    }
}
