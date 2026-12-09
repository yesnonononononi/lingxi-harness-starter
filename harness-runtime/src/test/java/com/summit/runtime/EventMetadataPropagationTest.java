package com.summit.runtime;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.AgentRuntimeParameters;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ConversationTranscriptSink;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.event.*;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.streaming.StreamingHandler;
import com.summit.core.runtime.RuntimeEnvironment;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.runtime.loop.ContextUsageReporter;
import com.summit.core.runtime.loop.LoopMessages;
import com.summit.core.runtime.workspace.Workspace;
import com.summit.core.tool.*;
import com.summit.runtime.context.RuntimeContext;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.loop.DefaultRuntimeLifeStyleManager;
import com.summit.runtime.model.ModelRequestFactory;
import com.summit.runtime.tool.DefaultToolExecutionManager;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import com.summit.core.conversation.event.AgentEventPublisher;
import com.summit.core.conversation.event.ContextEventPublisher;
import com.summit.core.conversation.event.ContextListener;
import com.summit.core.conversation.event.Event;
import com.summit.core.runtime.AgentStreamListener;
import com.summit.core.agent.ToolSpec;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class EventMetadataPropagationTest {
    private static final Map<String, Object> METADATA = Map.of("turnId", "9007199254740995");
    private final CapturingListener listener = new CapturingListener();
    private final RuntimeEventPublisher publisher = new RuntimeEventPublisher(List.of(listener));
    private final ContextEventPublisher contextPublisher = new ContextEventPublisher(List.of(listener));
    private final AgentEventPublisher agentPublisher = new AgentEventPublisher(List.of(listener));

    /** 本用例不涉及中断，传一个不触碰传输层的空句柄，而不是把 null 当作合法参数。 */
    private static final StreamingHandler NOOP_TRANSPORT = new StreamingHandler() {
        @Override
        public void cancel() {
        }

        @Override
        public boolean isCancelled() {
            return false;
        }
    };

    @Test
    void lifecycleAndContextEventsCarrySelectedMetadata() {
        Execution execution = execution("run", METADATA);
        DefaultRuntimeLifeStyleManager lifecycle = new DefaultRuntimeLifeStyleManager(publisher);
        lifecycle.onStart(execution);
        lifecycle.onSuspend(execution);
        lifecycle.onResume(execution);
        lifecycle.onComplete(execution);
        lifecycle.onCancel(execution);
        lifecycle.onError(execution, new IllegalStateException("failed"));
        ContextUsageReporter usage = new ContextUsageReporter(new DefaultTokenizer(), 1000, contextPublisher, 1);
        for (ContextUpdateEvent.Phase phase : ContextUpdateEvent.Phase.values()) {
            usage.publish(execution, phase, "");
        }

        assertEquals(9, listener.events.size());
        listener.events.forEach(event -> assertMetadata(event, METADATA));
    }

    @Test
    void modelFactoryCarriesMetadataToTextThinkingAndCompleteCallbacks() {
        Execution execution = execution("stream", METADATA);
        execution.setStreaming(true);
        ToolExecutionManager tools = new ToolExecutionManager() {
            public List<ToolExecuteResult> execute(ToolExecuteCommand command) { return List.of(); }
            public ToolRegistry toolRegistry() { return new ToolRegistry(List.of()); }
        };
        RuntimeContext context = RuntimeContext.builder()
                .runtimeEventPublisher(publisher).agentEventPublisher(agentPublisher).toolExecutionManager(tools)
                .conversationManager(DefaultConversationManager.builder()
                        .conversationTranscriptSink((id, ai, toolMessages, responseId, metadata) -> { })
                        .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                        .build())
                .build();
        ModelChatCommand command = new ModelRequestFactory(context).build(execution, List.of(), "1234567890123456789", null);
        command.streamingChatResponseHandler().onPartialResponse("hello", NOOP_TRANSPORT);
        command.streamingChatResponseHandler().onPartialThinking("reason", NOOP_TRANSPORT);
        command.streamingChatResponseHandler().onFinalResponse(ChatResponseEntity.builder()
                .aiMessageEntity(AiMessageEntity.builder().text("answer").build()).build());

        assertEquals(3, listener.events.size());
        listener.events.forEach(event -> assertMetadata(event, METADATA));
    }

    @Test
    void concurrentToolExecutionsAndFailureEventsKeepTheirOwnMetadata() {
        List<Map<String, Object>> received = new CopyOnWriteArrayList<>();
        ToolDefinition<?> tool = ToolDefinition.builder().id("test").name("test")
                .timeout(0L).maxOutput(1000).concurrentPolicy(ConcurrentPolicy.READ_ONLY)
                .executor(execution -> {
                    received.add(execution.getEventMetaData());
                    if ("fail".equals(execution.getArgs())) {
                        throw new IllegalStateException("failed");
                    }
                    return ToolExecuteResult.success("ok");
                }).build();
        ToolExecutionContext context = ToolExecutionContext.builder()
                .toolRegistry(new ToolRegistry(List.of(tool))).runtimeEventPublisher(publisher)
                .concurrentToolLimit(2).build();
        Map<String, Object> otherMetadata = Map.of("turnId", "other-turn");
        try (DefaultToolExecutionManager manager = new DefaultToolExecutionManager(context,
                invocation -> invocation.getMethod().invoke(invocation.getTarget(), invocation.getContext()),
                List.of())) {
            CompletableFuture<List<ToolExecuteResult>> first = CompletableFuture.supplyAsync(
                    () -> manager.execute(command("first", METADATA)));
            CompletableFuture<List<ToolExecuteResult>> second = CompletableFuture.supplyAsync(
                    () -> manager.execute(command("second", otherMetadata)));
            first.join();
            second.join();
        }

        // Each run has a success, a failure and a rejected unknown-tool call.
        assertEquals(10, listener.events.size());
        assertEquals(4, received.size());
        assertTrue(received.contains(METADATA));
        assertTrue(received.contains(otherMetadata));
        listener.events.forEach(event -> assertMetadata(event,
                "first".equals(event.executionId()) ? METADATA : otherMetadata));
    }

    @Test
    void eventsSnapshotMetadataAndLegacyConstructorsUseEmptyMetadata() {
        Map<String, Object> mutable = new HashMap<>(METADATA);
        ExecutionStartEvent event = new ExecutionStartEvent("run", mutable);
        mutable.put("turnId", "changed");

        assertEquals(METADATA, event.eventMetaData());
        assertThrows(UnsupportedOperationException.class,
                () -> event.eventMetaData().put("turnId", "changed"));
        assertEquals(Map.of(), new ExecutionStartEvent("legacy").eventMetaData());
        assertEquals(Map.of(), AgentPartialTextEvent.builder().executionId("legacy").build().eventMetaData());
        assertEquals(Map.of(), AgentCompleteTextEvent.builder().executionId("legacy").build().eventMetaData());
    }

    @Test
    void acceptedModelRoundPassesMetadataAndResponseIdToTranscriptSink() {
        AtomicReference<Map<String, Object>> received = new AtomicReference<>();
        AtomicReference<String> responseId = new AtomicReference<>();
        ConversationTranscriptSink sink = (id, ai, tools, response, metadata) -> {
            responseId.set(response);
            received.set(metadata);
        };
        DefaultConversationManager conversations = DefaultConversationManager.builder()
                .conversationTranscriptSink(sink)
                .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .build();
        Execution execution = execution("transcript", METADATA);
        execution.setTokenUsage(TokenUsageEntity.empty());

        conversations.addMessage(LoopMessages.builder().execution(execution).response(ChatResponseEntity.builder()
                .responseId("1234567890123456789")
                .aiMessageEntity(AiMessageEntity.builder().text("answer").build())
                .tokenUsage(TokenUsageEntity.empty()).build()).toolExecuteResults(List.of()).build());

        assertEquals(METADATA, received.get());
        assertEquals("1234567890123456789", responseId.get(),
                "The identity of the round must reach the sink unchanged");
    }

    @Test
    void requestBuilderSnapshotsSelectedMetadata() {
        Map<String, Object> mutable = new HashMap<>(METADATA);
        AgentRuntimeParameters parameters = AgentRuntimeParameters.builder().eventMetaData(mutable).build();
        mutable.put("turnId", "changed");

        assertEquals(METADATA, parameters.getEventMetaData());
    }
    private void assertMetadata(Event event, Map<String, Object> expected) {
        assertEquals(expected, event.eventMetaData(), event.type());
        assertFalse(event.eventMetaData().containsKey("private"), event.type());
    }

    private Execution execution(String id, Map<String, Object> metadata) {
        AgentRequest request = AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("task")))
                        .build())
                .executionId(id)
                .runtimeParameters(AgentRuntimeParameters.builder()
                        .attributes(Map.of("private", "internal"))
                        .eventMetaData(metadata).build()).build();
        return Execution.create(request, "agent");
    }

    private ToolExecuteCommand command(String id, Map<String, Object> metadata) {
        return ToolExecuteCommand.builder()
                .requests(List.of(
                new ToolCallRequest(id + "-success", "test", 0, "{}"),
                new ToolCallRequest(id + "-failure", "test", 1, "fail"),
                new ToolCallRequest(id + "-unknown", "missing", 2, "{}")))
                .executionId(id)
                .workspace(workspace())
                .attributes(Map.of("private", "internal"))
                .eventMetaData(metadata)
                .toolSpec(ToolSpec.builder().toolList(List.of("test")).build())
                .responseId("1234567890123456789")
                .build();
    }

    private Workspace workspace() {
        return new Workspace() {
            public String id() { return "workspace"; }
            public RuntimeEnvironment runtimeEnvironment() { return null; }
            public String workDir() { return "."; }
            public Path resolve(String path) { return Path.of(path); }
        };
    }

    private static class CapturingListener implements RuntimeListener, AgentStreamListener, ContextListener {
        @Override public int order() { return 0; }
        private final List<Event> events = new CopyOnWriteArrayList<>();
        public void onExecutionStart(ExecutionStartEvent event) { events.add(event); }
        public void onExecutionSuspended(ExecutionSuspendedEvent event) { events.add(event); }
        public void onExecutionResumed(ExecutionResumedEvent event) { events.add(event); }
        public void onExecutionCompleted(ExecutionCompleteEvent event) { events.add(event); }
        public void onExecutionCancelled(ExecutionCancelledEvent event) { events.add(event); }
        public void onExecutionError(ExecutionErrorEvent event) { events.add(event); }
        public void onPartialText(AgentPartialTextEvent event) { events.add(event); }
        public void onPartialThinking(AgentPartialThinkingEvent event) { events.add(event); }
        public void onCompleteText(AgentCompleteTextEvent event) { events.add(event); }
        public void onContextUpdated(ContextUpdateEvent event) { events.add(event); }
        public void onToolCall(ToolCallStartEvent event) { events.add(event); }
        public void onToolCallOutput(ToolCallEndEvent event) { events.add(event); }
    }
}
