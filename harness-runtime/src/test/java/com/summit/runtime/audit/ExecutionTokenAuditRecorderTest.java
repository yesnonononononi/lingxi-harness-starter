package com.summit.runtime.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.AgentRuntimeParameters;
import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.agent.Image;
import com.summit.core.audit.AuditStatus;
import com.summit.core.audit.TokenAuditor;
import com.summit.core.audit.token.TokenAuditDocument;
import com.summit.core.conversation.event.AgentAuditFailedEvent;
import com.summit.core.conversation.event.AgentAuditRecordedEvent;
import com.summit.core.conversation.event.AgentTokenAuditFailedEvent;
import com.summit.core.conversation.event.AgentTokenAuditRecordedEvent;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.RuntimeEventType;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.json.ExecutionJson;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.runtime.RuntimeListener;
import com.summit.core.tool.ExecutionFinishTool;
import com.summit.core.tool.ToolRegistry;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.runtime.agent.AgentConfig;
import com.summit.runtime.conversation.ContextDynamicAssembler;
import com.summit.runtime.conversation.DefaultTokenizer;
import openAi.OpenAiTokenizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionTokenAuditRecorderTest {
    private final List<AgentAuditRecordedEvent> recorded = new ArrayList<>();
    private final List<AgentAuditFailedEvent> failed = new ArrayList<>();
    private final RuntimeListener listener = new RuntimeListener() {
        @Override public int order() { return 0; }
        @Override
        public void onAuditRecorded(AgentAuditRecordedEvent event) {
            recorded.add(event);
        }

        @Override
        public void onAuditFailed(AgentAuditFailedEvent event) {
            failed.add(event);
        }
    };
    private final TokenAuditor failingAuditor = messages -> {
        throw new IllegalStateException("audit unavailable");
    };

    @Test
    void unsupportedAttachmentStillPublishesTheRemainingAudit() {
        var auditor = new DefaultTokenAuditor(new DefaultTokenizer(),
                AgentConfig.builder().maxTokens(1000).build(), new ToolRegistry(List.of()));
        var execution = execution(ExecutionState.COMPLETED);
        execution.getMessages().add(UserMessageEntity.from(Image.from("unused")));
        var recorder = new ExecutionTokenAuditRecorder(auditor, new RuntimeEventPublisher(List.of(listener)));

        recorder.record(execution);

        assertTrue(failed.isEmpty());
        assertEquals(1, recorded.size());
        var event = assertInstanceOf(AgentTokenAuditRecordedEvent.class, recorded.getFirst());
        assertEquals(AuditStatus.FAILED, event.contextAudit().otherTokens().attachmentTokens().getStatus());
        assertEquals(AuditStatus.SUCCESS, event.contextAudit().otherTokens().memoryTokens().getStatus());
        assertEquals(AuditStatus.SUCCESS, event.contextAudit().assistantTokens().getStatus());
    }

    @ParameterizedTest
    @EnumSource(value = ExecutionState.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void publishesFailureWithExecutionIdentityAndSerializableReason(ExecutionState state) {
        Execution execution = execution(state);
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                failingAuditor, new RuntimeEventPublisher(List.of(listener)));

        assertDoesNotThrow(() -> recorder.record(execution));

        assertTrue(recorded.isEmpty());
        assertEquals(1, failed.size());
        AgentTokenAuditFailedEvent event = assertInstanceOf(AgentTokenAuditFailedEvent.class, failed.getFirst());
        assertEquals(execution.getId(), event.executionId());
        assertEquals(state, event.executionState());
        assertEquals(state, execution.getExecutionState());
        assertEquals(RuntimeEventType.AGENT_TOKEN_AUDIT_FAILED.type(), event.type());
        assertEquals(IllegalStateException.class.getName(), event.errorType());
        assertEquals("audit unavailable", event.errorMessage());
        assertNotNull(event.timestamp());
        assertEquals(execution.eventMetaData(), event.eventMetaData());
        assertThrows(UnsupportedOperationException.class, () -> event.eventMetaData().put("turnId", "other"));

        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        JsonNode json = mapper.valueToTree(event);
        assertEquals("audit-run", json.path("executionId").asText());
        assertEquals("turn-1", json.path("metaData").path("turnId").asText());
        assertEquals(event.errorType(), json.path("errorType").asText());
        assertEquals(event.errorMessage(), json.path("errorMessage").asText());
    }

    /** Suspended is audited on purpose: it is the approval wait, when the panel is looked at. */
    @Test
    void auditsASuspendedExecutionWithoutWaitingForTheTerminalState() {
        var auditor = new DefaultTokenAuditor(new DefaultTokenizer(),
                AgentConfig.builder().maxTokens(1000).build(), new ToolRegistry(List.of()));
        Execution execution = execution(ExecutionState.SUSPENDED);
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                auditor, new RuntimeEventPublisher(List.of(listener)));

        recorder.record(execution);

        assertTrue(failed.isEmpty());
        assertEquals(1, recorded.size());
        var event = assertInstanceOf(AgentTokenAuditRecordedEvent.class, recorded.getFirst());
        assertEquals(ExecutionState.SUSPENDED, event.executionState());
        assertEquals(AuditStatus.SUCCESS, event.contextAudit().userTokens().getStatus());
    }

    @ParameterizedTest
    @EnumSource(value = ExecutionState.class, names = {"CREATED", "RUNNING"})
    void skipsAuditingNonterminalExecutions(ExecutionState state) {
        AtomicInteger attempts = new AtomicInteger();
        TokenAuditor auditor = messages -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("must not audit");
        };
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                auditor, new RuntimeEventPublisher(List.of(listener)));

        recorder.record(execution(state));

        assertEquals(0, attempts.get());
        assertTrue(recorded.isEmpty());
        assertTrue(failed.isEmpty());
    }

    @Test
    void keepsPartialAuditFailuresInTheRecordedResult() {
        Execution execution = execution(ExecutionState.COMPLETED);
        execution.getMessages().add(ToolMessageEntity.builder()
                .id("missing-call").name("read").toolOutput("result").build());
        DefaultTokenAuditor auditor = new DefaultTokenAuditor(
                new DefaultTokenizer(), AgentConfig.builder().maxTokens(1000).build(),
                new ToolRegistry(List.of()));
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                auditor, new RuntimeEventPublisher(List.of(listener)));

        recorder.record(execution);

        assertTrue(failed.isEmpty());
        assertEquals(1, recorded.size());
        AgentTokenAuditRecordedEvent event = assertInstanceOf(AgentTokenAuditRecordedEvent.class, recorded.getFirst());
        assertEquals(AuditStatus.FAILED, event.contextAudit().toolTokens().getStatus());
        assertEquals(AuditStatus.SUCCESS, event.contextAudit().userTokens().getStatus());
    }

    @Test
    void publishesAndSerializesToolDefinitionEstimates() throws Exception {
        ToolDefinition<ToolExecutor> definition = ToolDefinition.<ToolExecutor>builder()
                .id("lookup").name("lookup").description("Find a file")
                .parametersJsonSchema("{\"type\":\"object\"}").maxOutput(64).timeout(5L)
                .executor(ignored -> ToolExecuteResult.success("ok")).build();
        DefaultTokenizer tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        DefaultTokenAuditor auditor = new DefaultTokenAuditor(tokenizer,
                AgentConfig.builder().maxTokens(1000).build(),
                new ToolRegistry(List.of(definition)));
        Execution execution = execution(ExecutionState.COMPLETED);
        execution.getAgentRequest().getToolSpec().setToolList(List.of("lookup"));
        execution.getAgentRequest().getContextSpec().setMemory(List.of("project memory"));
        execution.getMessages().add(ContextDynamicAssembler.builder()
                .contextSpec(ContextSpec.builder().memory(List.of("project memory")).build())
                .scope(McpToolScope.EMPTY)
                .skills(List.of())
                .build());
        execution.getMessages().add(UserMessageEntity.from(
                Image.builder().base64Data("unused").detailLevel(Image.DetailLevel.LOW).build()));
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                auditor, new RuntimeEventPublisher(List.of(listener)));

        recorder.record(execution);

        assertTrue(failed.isEmpty());
        assertEquals(1, recorded.size());
        AgentTokenAuditRecordedEvent event = assertInstanceOf(AgentTokenAuditRecordedEvent.class, recorded.getFirst());
        int expected = tokenizer.count(List.of(), List.of(definition, ExecutionFinishTool.definition()));
        assertTrue(expected > 0);
        assertEquals(expected, event.contextAudit().otherTokens().toolDefinitionTokens().getTokenMeta());
        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        JsonNode json = mapper.valueToTree(event);
        assertEquals(expected, json.path("contextAudit").path("otherTokens")
                .path("toolDefinitionTokens").path("tokenMeta").asInt());
        assertEquals(0, json.path("contextAudit").path("otherTokens")
                .path("mcpToolDefinitionTokens").path("tokenMeta").asInt());
        TokenAuditDocument restored = mapper.treeToValue(json.path("contextAudit"), TokenAuditDocument.class);
        assertEquals(AuditStatus.SUCCESS, restored.otherTokens().toolDefinitionTokens().getStatus());
        assertEquals(expected / 1000.0, restored.otherTokens().toolDefinitionTokens().getRatioByMaxRange());
        assertEquals(expected, restored.otherTokens().toolDefinitionTokens().getTokenMeta());
        assertEquals(tokenizer.countText("project memory"), restored.otherTokens().memoryTokens().getTokenMeta());
        assertEquals(AuditStatus.SUCCESS, restored.otherTokens().memoryTokens().getStatus());
        assertEquals(85, restored.otherTokens().attachmentTokens().getTokenMeta());
        assertEquals(0.085, restored.otherTokens().attachmentTokens().getRatioByMaxRange());
        assertEquals(AuditStatus.SUCCESS, restored.otherTokens().attachmentTokens().getStatus());
    }

    @Test
    void continuesDeliveringFailureWhenOneListenerThrows() {
        RuntimeListener throwingListener = new RuntimeListener() {
            @Override public int order() { return 0; }
            @Override
            public void onAuditFailed(AgentAuditFailedEvent event) {
                throw new IllegalStateException("listener unavailable");
            }
        };
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(
                failingAuditor, new RuntimeEventPublisher(List.of(throwingListener, listener)));

        assertDoesNotThrow(() -> recorder.record(execution(ExecutionState.COMPLETED)));

        assertEquals(1, failed.size());
        assertTrue(recorded.isEmpty());
    }

    @Test
    void doesNotPropagateOrRetryFailurePublicationErrors() {
        AtomicInteger publications = new AtomicInteger();
        RuntimeEventPublisher publisher = new RuntimeEventPublisher(List.of()) {
            @Override
            public void onAuditFailed(AgentAuditFailedEvent event) {
                publications.incrementAndGet();
                throw new IllegalStateException("publisher unavailable");
            }
        };
        Execution execution = execution(ExecutionState.COMPLETED);
        ExecutionTokenAuditRecorder recorder = new ExecutionTokenAuditRecorder(failingAuditor, publisher);

        assertDoesNotThrow(() -> recorder.record(execution));

        assertEquals(1, publications.get());
        assertEquals(ExecutionState.COMPLETED, execution.getExecutionState());
    }

    private Execution execution(ExecutionState state) {
        AgentRequest request = AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("task")))
                        .build())
                .executionId("audit-run")
                .runtimeParameters(AgentRuntimeParameters.builder()
                        .eventMetaData(Map.of("turnId", "turn-1")).build())
                .build();
        Execution execution = Execution.create(request, "agent-1");
        execution.setExecutionState(state);
        return execution;
    }
}
