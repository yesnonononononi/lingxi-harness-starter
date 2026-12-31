package com.summit.core.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.fasterxml.jackson.databind.exc.ValueInstantiationException;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.summit.core.agent.*;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.message.*;
import com.summit.core.conversation.message.content.*;
import com.summit.core.workspace.BasicWorkspaceSpec;
import com.summit.core.workspace.WorkspaceAccessMode;
import com.summit.core.workspace.WorkspaceOptions;
import com.summit.core.workspace.WorkspaceSpec;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionJsonTest {
    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void restoresCompactionMarkersAndLegacyUserMessages() throws Exception {
        UserMessageEntity pending = UserMessageEntity.from("pending").markPendingCompaction();
        Execution original = Execution.builder().agentRequest(AgentRequest.builder().build()).messages(List.of(
                pending, pending.retainForCompaction(true), UserMessageEntity.from("ordinary"))).build();

        Execution restored = mapper.readValue(mapper.writeValueAsString(original), Execution.class);

        assertEquals(Map.of(UserMessageEntity.COMPACT, false),
                assertInstanceOf(UserMessageEntity.class, restored.getMessages().get(0)).getAttrs());
        assertEquals(Map.of(UserMessageEntity.COMPACT, true),
                assertInstanceOf(UserMessageEntity.class, restored.getMessages().get(1)).getAttrs());
        assertFalse(assertInstanceOf(UserMessageEntity.class, restored.getMessages().get(2)).hasCompactionMarker());
    }

    @Test
    void roundTripsTheRequestWindowsAndTheLatchedWindow() throws Exception {
        ContextWindow window = ContextWindow.builder()
                .inputTokens(8_000).compactionThreshold(0.9).summaryAttempts(3).build();
        ImageWindow images = ImageWindow.builder().maxImages(4).retainImages(2).roundInjectLimit(1).build();
        Execution original = Execution.builder().id("windows")
                .agentRequest(AgentRequest.builder().contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("task")))
                        .contextWindow(window).imageWindow(images).build()).build())
                .compactionState(new CompactionState(1, 1, true, 1, window))
                .build();

        Execution restored = mapper.readValue(mapper.writeValueAsString(original), Execution.class);

        assertEquals(window, restored.getAgentRequest().getContextSpec().getContextWindow());
        assertEquals(window, restored.contextWindow());
        assertEquals(images, restored.getAgentRequest().getContextSpec().getImageWindow());
        assertEquals(images, restored.imageWindow());
        assertEquals(window, restored.getCompactionState().latchedWindow());
        String written = mapper.writeValueAsString(restored);
        assertFalse(written.contains("effectiveContextWindow"),
                "the derived accessors are not wire fields: " + written);
        assertFalse(written.contains("effectiveImageWindow"), written);
    }

    @Test
    void freezesTheWindowBudgetAtTheFirstReadAndKeepsItInTheSnapshot() throws Exception {
        ContextSpec spec = ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("task")))
                .contextWindow(ContextWindow.builder().inputTokens(8_000).build())
                .build();
        Execution original = Execution.builder().id("frozen")
                .agentRequest(AgentRequest.builder().contextSpec(spec).build()).build();

        assertEquals(8_000, original.frozenContextInputTokens());
        spec.setContextWindow(ContextWindow.builder().inputTokens(2_000).build());
        assertEquals(8_000, original.frozenContextInputTokens(),
                "a mid-run window revision does not re-cut a budgeted section");
        assertEquals(2_000, original.contextWindow().inputTokens(),
                "compaction still judges by the live window");

        Execution restored = mapper.readValue(mapper.writeValueAsString(original), Execution.class);
        assertEquals(8_000, restored.frozenContextInputTokens(), "a resumed run keeps the frozen budget");
    }

    @Test
    void aStoredBudgetThatCannotSizeASectionIsReplacedByTheWindowInForce() throws Exception {
        Execution restored = mapper.readValue(
                "{\"id\":\"non-positive\",\"frozenContextInputTokens\":0,"
                        + "\"agentRequest\":{\"contextSpec\":{\"systemPrompt\":\"role\","
                        + "\"contextWindow\":{\"inputTokens\":8000}}}}",
                Execution.class);

        assertEquals(8_000, restored.frozenContextInputTokens(),
                "a frozen budget of zero or less cannot size a section, so the window in force latches instead");
    }

    @Test
    void restoresSnapshotsWrittenBeforeTheWindowsMovedOntoTheRequest() throws Exception {
        Execution restored = mapper.readValue(
                "{\"id\":\"legacy\",\"agentRequest\":{\"contextSpec\":{\"systemPrompt\":\"role\"}},"
                        + "\"compactionState\":{\"summaryGeneration\":1,\"summaryAttempts\":1,"
                        + "\"summaryUnavailable\":true,\"pruneGeneration\":1}}",
                Execution.class);

        assertNull(restored.getAgentRequest().getContextSpec().getContextWindow());
        assertNull(restored.getAgentRequest().getContextSpec().getImageWindow());
        assertNull(restored.getCompactionState().latchedWindow());
        assertEquals(ContextWindow.DEFAULT, restored.contextWindow(),
                "an unstated window is the framework default");
        assertEquals(ImageWindow.DEFAULT, restored.imageWindow());
        assertTrue(restored.getCompactionState().summaryUnavailable(),
                "a legacy latch has no verdict window and stays exactly as stored");
    }

    /**
     * A window that cannot work must never reach the loop: it is rejected while the snapshot or the
     * request is decoded, so no consumer has to decide what an impossible window would mean.
     */
    @Test
    void anInvalidWindowIsRejectedWhileDecoding() {
        for (String window : List.of("{\"compactionThreshold\":1.5}", "{\"inputTokens\":0}",
                "{\"summaryAttempts\":0}")) {
            ValueInstantiationException error = assertThrows(ValueInstantiationException.class,
                    () -> mapper.readValue("{\"id\":\"bad\",\"agentRequest\":{\"contextSpec\":"
                            + "{\"contextWindow\":" + window + "}}}", Execution.class), window);
            assertInstanceOf(IllegalArgumentException.class, error.getCause(), error.getMessage());
        }
        ValueInstantiationException images = assertThrows(ValueInstantiationException.class,
                () -> mapper.readValue("{\"id\":\"bad\",\"agentRequest\":{\"contextSpec\":"
                        + "{\"imageWindow\":{\"retainImages\":20}}}}", Execution.class));
        assertInstanceOf(IllegalArgumentException.class, images.getCause(), images.getMessage());
    }

    @Test
    void ignoresRetiredWriteTrackingInLegacySnapshots() throws Exception {
        Execution restored = mapper.readValue(
                "{\"id\":\"legacy\",\"agentRequest\":{},\"writeToolExecuted\":true}", Execution.class);
        assertEquals("legacy", restored.getId());
        assertFalse(mapper.readTree(mapper.writeValueAsString(restored)).has("writeToolExecuted"));
        assertThrows(com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException.class,
                () -> mapper.readValue("{\"unexpectedField\":true}", Execution.class));
    }

    /**
     * Removed request fields still sit in stored snapshots; the mapper runs with unknown-property
     * detection on, so without an explicit ignore a resume would fail on history it wrote itself.
     */
    @Test
    void ignoresRetiredRequestFieldsInLegacySnapshots() throws Exception {
        Execution restored = mapper.readValue(
                "{\"id\":\"legacy\",\"agentRequest\":{\"executionId\":\"e-1\",\"task\":[\"delegated work\"],"
                        + "\"imageGenerationOptions\":{\"size\":\"1536x1024\"},"
                        + "\"runtimeParameters\":{\"allowOutsideWorkspace\":true,\"attributes\":{\"a\":1}}}}",
                Execution.class);

        assertEquals("e-1", restored.getAgentRequest().getExecutionId());
        assertEquals(Map.of("a", 1), restored.getAgentRequest().runtimeParametersOrDefault().getAttributes());
        String written = mapper.writeValueAsString(restored);
        assertFalse(written.contains("task"), "the retired field is not written back: " + written);
        assertFalse(written.contains("allowOutsideWorkspace"), "the retired flag is not written back: " + written);
        assertFalse(written.contains("imageGenerationOptions"), "retired media options are not written back: " + written);
    }

    /** Retired per-call fields survive in stored snapshots and must restore without failure. */
    @Test
    void ignoresRetiredIntentionInLegacyToolCalls() throws Exception {        Execution restored = mapper.readValue(
                "{\"id\":\"legacy\",\"agentRequest\":{},\"aiMessage\":{\"type\":\"AI\",\"text\":\"answer\",\"toolCalls\":"
                        + "[{\"id\":\"c1\",\"name\":\"search\",\"arguments\":\"{}\",\"intention\":\"lookup\"}]}}",
                Execution.class);
        ToolCallRequest call = restored.getAiMessage().getToolCalls().getFirst();
        assertEquals("c1", call.id());
        assertEquals("{}", call.arguments());
        assertFalse(mapper.readTree(mapper.writeValueAsString(call)).has("intention"));
    }


    @Test
    void restoresToolMessageStoredBeforeOutputRename() throws Exception {
        Execution restored = mapper.readValue(
                "{\"id\":\"legacy\",\"agentRequest\":{},\"messages\":[{\"type\":\"TOOL\",\"id\":\"c1\","
                        + "\"name\":\"search\",\"text\":\"legacy output\"}]}",
                Execution.class);

        ToolMessageEntity tool = assertInstanceOf(ToolMessageEntity.class, restored.getMessages().getFirst());
        assertEquals("legacy output", tool.getToolOutput());
        assertEquals("legacy output", tool.text());
        assertFalse(mapper.readTree(mapper.writeValueAsString(tool)).has("text"));
    }

    @Test
    void restoresExecutionAndEveryMessageAndContentType() throws Exception {
        AiMessageEntity ai = AiMessageEntity.builder().text("answer").thinking("reason")
                .attributes(Map.of("thinking_signature", "signed", "redacted_thinking", List.of("opaque")))
                .toolCalls(List.of(new ToolCallRequest("call-1", "search", 0, "{}"),
                        new ToolCallRequest("call-2", "search", 1, "{\"query\":\"next\"}"))).build();
        List<Message> messages = List.of(
                SystemMessageEntity.builder().text("system").build(),
                UserMessageEntity.builder().content(List.of(TextContent.from("question"),
                        ImageContent.from(Image.from("aGVsbG8=")), new AudioContent(),
                        new VideoContent(), new PdfFileContent())).build(),
                ai, ToolMessageEntity.builder().id("call-1").name("search").toolOutput("result").isError(true).build());
        Instant timestamp = Instant.parse("2026-09-27T01:02:03.123456789Z");
        Execution original = Execution.builder().id("exec-1").agentId("agent-1")
                .executionState(ExecutionState.SUSPENDED).createAt(timestamp).startAt(timestamp)
                .completedAt(timestamp).messages(messages).aiMessage(ai)
                .tokenUsage(new TokenUsageEntity(12, new TokenUsageEntity.InputTokens(8, 3),
                        new TokenUsageEntity.OutputTokens(4, 2))).streaming(true)
                .maxSteps(9).errorMessage("example")
                .agentRequest(AgentRequest.builder()
                        .contextSpec(ContextSpec.builder()
                                .context(messages)
                                .systemPrompt("system")
                                .build())
                        .executionId("exec-1")
                        .toolSpec(ToolSpec.builder().toolList(List.of("search")).build())
                        .workspaceSpec(new BasicWorkspaceSpec("local", "/tmp/work", "tenant", Map.of("x", "y")))
                        .runtimeParameters(AgentRuntimeParameters.builder()
                                .attributes(Map.of("attempt", 2, "labels", List.of("a", "b"))).build())
                        .modelConfigSpec(SensitiveDataSpec.builder().id(2113133924577333249L).version(7).build())
                        .mcpConfigSpec(SensitiveDataSpec.builder().id(99L).version(3).build())
                        .build()).build();

        String json = mapper.writeValueAsString(original);
        Execution restored = mapper.readValue(json, Execution.class);

        assertEquals(List.of(0, 1), restored.getAiMessage().getToolCalls().stream()
                .map(ToolCallRequest::requestIndex).toList());
        assertEquals(mapper.readTree(json), mapper.readTree(mapper.writeValueAsString(restored)));
        assertEquals(timestamp, restored.getCreateAt());
        assertEquals(ExecutionState.SUSPENDED, restored.getExecutionState());
        assertInstanceOf(SystemMessageEntity.class, restored.getMessages().get(0));
        UserMessageEntity user = assertInstanceOf(UserMessageEntity.class, restored.getMessages().get(1));
        assertInstanceOf(AiMessageEntity.class, restored.getMessages().get(2));
        ToolMessageEntity tool = assertInstanceOf(ToolMessageEntity.class, restored.getMessages().get(3));
        assertEquals("call-1", tool.getId());
        assertEquals("search", tool.getName());
        assertEquals("result", tool.getToolOutput());
        assertEquals("result", tool.text());
        assertTrue(tool.isError());
        assertInstanceOf(TextContent.class, user.getContent().get(0));
        assertEquals("aGVsbG8=", assertInstanceOf(ImageContent.class, user.getContent().get(1)).getImage().getBase64Data());
        assertInstanceOf(AudioContent.class, user.getContent().get(2));
        assertInstanceOf(VideoContent.class, user.getContent().get(3));
        assertInstanceOf(PdfFileContent.class, user.getContent().get(4));
        assertInstanceOf(UserMessageEntity.class, restored.getAgentRequest().getContextSpec().getContext().get(1));
        assertEquals(original.getAgentRequest().getWorkspaceSpec(), restored.getAgentRequest().getWorkspaceSpec());
        assertEquals(original.getAgentRequest().getModelConfigSpec(), restored.getAgentRequest().getModelConfigSpec());
        assertEquals(99L, restored.getAgentRequest().getMcpConfigSpec().getId().longValue());
        assertEquals(3, restored.getAgentRequest().getMcpConfigSpec().getVersion());
        assertEquals(ai.getToolCalls(), restored.getAiMessage().getToolCalls());
        assertEquals(ai.getAttributes(), restored.getAiMessage().getAttributes());
        assertEquals(12, restored.getTokenUsage().getTotalTokens());
        assertEquals(new TokenUsageEntity.InputTokens(8, 3), restored.getTokenUsage().getInputTokens());
        assertEquals(new TokenUsageEntity.OutputTokens(4, 2), restored.getTokenUsage().getOutputTokens());
        restored.getTokenUsage().add(new TokenUsageEntity(5, new TokenUsageEntity.InputTokens(3, 1),
                new TokenUsageEntity.OutputTokens(2, 1)));
        assertEquals(17, restored.getTokenUsage().getTotalTokens());
        assertEquals(new TokenUsageEntity.InputTokens(11, 4), restored.getTokenUsage().getInputTokens());
        assertEquals(new TokenUsageEntity.OutputTokens(6, 3), restored.getTokenUsage().getOutputTokens());
    }

    @Test
    void restoresMinimalExecutionAndBuilderDefaults() throws Exception {
        Execution execution = mapper.readValue("{\"id\":\"minimal\",\"agentRequest\":{}}", Execution.class);
        assertEquals("minimal", execution.getId());
        assertNull(execution.getMessages());
        assertEquals(List.of(), execution.getAgentRequest().getContextSpec().getContext());
        assertNotNull(execution.getAgentRequest().getRuntimeParameters());
        assertNull(execution.getAgentRequest().getWorkspaceSpec());
        assertEquals(mapper.valueToTree(execution),
                mapper.valueToTree(mapper.readValue(mapper.writeValueAsString(execution), Execution.class)));
    }

    @Test
    void supportsExplicitlyRegisteredWorkspaceImplementations() throws Exception {
        ObjectMapper custom = ExecutionJson.newObjectMapper(new NamedType(TestWorkspace.class, "test"));
        Execution original = Execution.builder().agentRequest(AgentRequest.builder()
                .workspaceSpec(new TestWorkspace("test", "/work", "extra")).build()).build();
        String json = custom.writeValueAsString(original);
        Execution restored = custom.readValue(json, Execution.class);
        assertEquals(original.getAgentRequest().getWorkspaceSpec(), restored.getAgentRequest().getWorkspaceSpec());
        assertThrows(InvalidTypeIdException.class, () -> mapper.readValue(json, Execution.class));
    }

    @Test
    void restoresWorkspaceOptions() throws Exception {
        Execution original = Execution.builder().agentRequest(AgentRequest.builder()
                .toolSpec(ToolSpec.builder()
                        .toolList(List.of("read_file", "edit_file"))
                        .forbiddenTools(List.of("edit_file"))
                        .build())
                .workspaceOptions(WorkspaceOptions.builder()
                        .workDir("/workspace")
                        .accessMode(WorkspaceAccessMode.READ_ONLY)
                        .environment(Map.of("FOO", "bar"))
                        .build())
                .build()).build();

        Execution restored = mapper.readValue(mapper.writeValueAsString(original), Execution.class);
        assertEquals(original.getAgentRequest().getToolSpec(), restored.getAgentRequest().getToolSpec());
        assertEquals(original.getAgentRequest().getWorkspaceOptions(), restored.getAgentRequest().getWorkspaceOptions());
    }

    @Test
    void rejectsUnknownMessageTypes() {
        assertThrows(InvalidTypeIdException.class, () -> mapper.readValue(
                "{\"messages\":[{\"type\":\"java.lang.Runtime\"}]}", Execution.class));
    }


    public record TestWorkspace(String provider, String workDir, String extra) implements WorkspaceSpec {}
}
