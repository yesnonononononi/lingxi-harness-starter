package com.summit.runtime.audit;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.agent.Image;
import com.summit.core.audit.AuditStatus;
import com.summit.core.audit.DocumentElement;
import com.summit.core.audit.token.TokenAuditDocument;
import com.summit.core.audit.token.tool.ToolAuditDocument;
import com.summit.core.audit.token.tool.ToolElement;
import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.conversation.api.ToolCallRequest;
import com.summit.core.conversation.message.AiMessageEntity;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.ToolMessageEntity;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.conversation.message.content.ImageContent;
import com.summit.core.conversation.message.content.PdfFileContent;
import com.summit.core.mcp.McpToolGateway;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutor;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.conversation.ContextDynamicAssembler;
import com.summit.runtime.conversation.DefaultTokenizer;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.harness.net.openai.OpenAiTokenizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

class DefaultTokenAuditorTest {
    @Test
    void countsMemoryInsideTheDynamicContextRatherThanAsSystemOrUserTokens() {
        var tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        String body = "project conventions\nuser preferences";
        var request = AgentRequest.builder().contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("task")))
                .memory(java.util.Arrays.asList("project conventions", null, "  ", "user preferences"))
                .contextWindow(ContextWindow.builder().inputTokens(1000).build())
                .build()).build();
        var execution = Execution.create(request, "agent");
        var conversations = DefaultConversationManager.builder().contextAttachmentProvider(ContextAttachmentProvider.NONE).tokenizer(tokenizer).build();
        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);
        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);

        var audit = auditor(tokenizer).analysis(execution);
        Message dynamicContext = dynamicMessage(execution);

        assertCount(audit.otherTokens().memoryTokens(), tokenizer.countText(body));
        assertEquals("<context>\n" + ContextDynamicAssembler.LEGEND + "\n\n## Memory Prompt\n" + body
                        + "\n" + ContextDynamicAssembler.CLOSE_LABEL,
                dynamicContext.text(),
                "memory moved out of the system prompt into the per-round context");

        // The cacheable system prompt holds the environment section only.
        assertEquals(tokenizer.count(List.of(execution.getMessages().getFirst())),
                audit.systemTokens().getTokenMeta());
        // The per-round block gets its own bucket instead of being blamed on the user.
        assertCount(audit.otherTokens().dynamicContextTokens(), tokenizer.count(List.of(dynamicContext)));
        assertCount(audit.userTokens(), tokenizer.count(List.of(UserMessageEntity.from("task"))));
        assertCount(audit.otherTokens().attachmentTokens(), 0);
    }

    @Test
    void theDisjointBucketsShareOneContextTotal() {
        var tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        var request = AgentRequest.builder().contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("task")))
                .memory(java.util.Arrays.asList("project conventions", "user preferences"))
                .build()).build();
        var execution = Execution.create(request, "agent");
        var conversations = DefaultConversationManager.builder()
                .contextAttachmentProvider(ContextAttachmentProvider.NONE).tokenizer(tokenizer).build();
        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);

        var audit = auditor(tokenizer).analysis(execution);
        double sum = audit.assistantTokens().getRatioByTotal() + audit.userTokens().getRatioByTotal()
                + audit.systemTokens().getRatioByTotal() + audit.toolTokens().getRatioByTotal()
                + audit.otherTokens().toolDefinitionTokens().getRatioByTotal()
                + audit.otherTokens().mcpToolDefinitionTokens().getRatioByTotal()
                + audit.otherTokens().dynamicContextTokens().getRatioByTotal()
                + audit.otherTokens().attachmentTokens().getRatioByTotal();

        assertEquals(1.0, sum, 1e-9, "memory is a slice of the dynamic context, not a bucket beside it");
        assertTrue(audit.otherTokens().memoryTokens().getRatioByTotal() > 0);
        assertTrue(audit.otherTokens().memoryTokens().getRatioByTotal()
                < audit.otherTokens().dynamicContextTokens().getRatioByTotal());
    }

    /** The per-round context message, or an empty string when the request carries none. */
    private static String dynamicContext(Execution execution) {
        return dynamicMessage(execution).text();
    }

    /** The per-round context message itself, for counting. */
    private static Message dynamicMessage(Execution execution) {
        return execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance)
                .filter(message -> ((UserMessageEntity) message).hasContextContract())
                .findFirst().orElseThrow(() -> new AssertionError("no per-round context in this execution"));
    }

    @Test
    void countsOnlyRetainedUserAttachmentsWithoutTextOrMessageFraming() {
        var tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        Image low = Image.builder().base64Data("unused").detailLevel(Image.DetailLevel.LOW).build();
        Image high = Image.builder().base64Data("unused").detailLevel(Image.DetailLevel.HIGH).build();
        var user = UserMessageEntity.from("text must not be counted as an attachment", List.of(low, high));
        var execution = execution(List.of(user, AiMessageEntity.builder()
                        .attachments(com.summit.core.agent.GeneratedAttachments.ofImages(List.of(high))).build(),
                UserMessageEntity.builder().build()));

        var audit = auditor(tokenizer).analysis(execution);

        assertCount(audit.otherTokens().attachmentTokens(), 85 + 765);
        assertCount(audit.userTokens(), tokenizer.count(List.of(
                UserMessageEntity.from(user.text()), UserMessageEntity.builder().build())));
        assertEquals(3, user.getContent().size());
        assertEquals(audit, auditor(tokenizer).analysis(execution));
        // Audit the current snapshot after image-window trimming, not the original request history.
        execution.setMessages(List.of(UserMessageEntity.from("text only")));
        assertCount(auditor(tokenizer).analysis(execution).otherTokens().attachmentTokens(), 0);
    }

    @Test
    void distinguishesAbsentMemoryFromMissingMessageHistory() {
        var execution = execution(List.of());
        execution.getAgentRequest().getContextSpec().setMemory(null);
        var audit = auditor(new DefaultTokenizer()).analysis(execution);
        assertCount(audit.otherTokens().memoryTokens(), 0);
        assertCount(audit.otherTokens().attachmentTokens(), 0);

        execution.setMessages(null);
        audit = auditor(new DefaultTokenizer()).analysis(execution);
        assertCount(audit.otherTokens().memoryTokens(), 0);
        assertEquals(AuditStatus.NO_DATA, audit.otherTokens().attachmentTokens().getStatus());
        assertNull(audit.otherTokens().attachmentTokens().getTokenMeta());
    }

    @Test
    void isolatesMemoryEstimationFailureFromOtherAuditFields() {
        var tokenizer = new DefaultTokenizer() {
            @Override
            public int countText(String text) {
                if ("broken memory".equals(text)) throw new IllegalStateException("memory failed");
                return super.countText(text);
            }
        };
        UserMessageEntity context = ContextDynamicAssembler.builder()
                .contextSpec(ContextSpec.builder().memory(List.of("broken memory")).build())
                .scope(McpToolScope.EMPTY)
                .skills(List.of())
                .build();
        var execution = execution(List.of(context, UserMessageEntity.from("task")));

        var audit = assertDoesNotThrow(() -> auditor(tokenizer).analysis(execution));

        assertEquals(AuditStatus.FAILED, audit.otherTokens().memoryTokens().getStatus());
        assertEquals("memory failed", audit.otherTokens().memoryTokens().getAuditDes());
        assertNull(audit.otherTokens().memoryTokens().getTokenMeta());
        assertCount(audit.otherTokens().attachmentTokens(), 0);
        assertEquals(AuditStatus.SUCCESS, audit.userTokens().getStatus());
    }

    @Test
    void reportsUnsupportedAttachmentsAsFailedInsteadOfPartialOrZeroTotals() {
        var tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        var execution = execution(List.of(UserMessageEntity.builder().content(List.of(
                ImageContent.from(Image.from("unused")), new PdfFileContent())).build()));

        var audit = assertDoesNotThrow(() -> auditor(tokenizer).analysis(execution));

        assertEquals(AuditStatus.FAILED, audit.otherTokens().attachmentTokens().getStatus());
        assertNull(audit.otherTokens().attachmentTokens().getTokenMeta());
        assertTrue(audit.otherTokens().attachmentTokens().getAuditDes().contains("supports only"));
        assertCount(audit.otherTokens().memoryTokens(), 0);
        assertEquals(AuditStatus.SUCCESS, audit.systemTokens().getStatus());
    }

    @Test
    void missingEstimatorFailsOnlyTheAttachmentDetail() {
        var execution = execution(List.of(UserMessageEntity.from(Image.from("unused"))));

        var audit = assertDoesNotThrow(() -> auditor(new DefaultTokenizer()).analysis(execution));

        assertEquals(AuditStatus.FAILED, audit.otherTokens().attachmentTokens().getStatus());
        assertNull(audit.otherTokens().attachmentTokens().getTokenMeta());
        assertCount(audit.otherTokens().memoryTokens(), 0);
        assertEquals(AuditStatus.SUCCESS, audit.assistantTokens().getStatus());
    }

    @Test
    void definitionLookupFailureDoesNotDiscardMemoryAndAttachmentDetails() {
        // getToolDefinitionList is the one call that can fail here; a broken registry must fail the
        // two definition buckets without discarding the rest of the report.
        ToolRegistry failing = new ToolRegistry(List.of()) {
            @Override
            public List<ToolDefinition<? extends ToolExecutor>> getToolDefinitionList() {
                throw new IllegalStateException("registry unavailable");
            }
        };
        DefaultTokenAuditor auditor = new DefaultTokenAuditor(new DefaultTokenizer(), failing);

        var audit = assertDoesNotThrow(() -> auditor.analysis(execution(List.of())));

        assertEquals(AuditStatus.FAILED, audit.otherTokens().toolDefinitionTokens().getStatus());
        assertEquals(AuditStatus.FAILED, audit.otherTokens().mcpToolDefinitionTokens().getStatus());
        assertCount(audit.otherTokens().memoryTokens(), 0);
        assertCount(audit.otherTokens().attachmentTokens(), 0);
    }

    private void assertCount(DocumentElement<Integer> element, int expected) {
        assertEquals(AuditStatus.SUCCESS, element.getStatus());
        assertEquals(expected, element.getTokenMeta());
        assertEquals(expected / 1000.0, element.getRatioByMaxRange());
    }

    @Test
    void countsToolMessagesAsOneBatchAndKeepsTheMcpBucketSeparateFromToolNames() {
        var tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        DefaultTokenAuditor auditor = auditor(tokenizer);
        var local = ToolMessageEntity.builder().id("local").name("MCP").toolOutput("local result").build();
        var remote = ToolMessageEntity.builder().id("remote").name("unprefixed")
                .isMcpTool(true).toolOutput("remote result").build();
        var skill = ToolMessageEntity.builder().id("skill").name("read_skill")
                .isSkillTool(true).toolOutput("skill result").build();
        String localArguments = "{\"path\":\"document.txt\"}";
        String skillArguments = "{\"name\":\"research\"}";
        var ai = AiMessageEntity.builder().toolCalls(List.of(
                new ToolCallRequest("local", "MCP", 0, localArguments),
                new ToolCallRequest("remote", "unprefixed", 1, null),
                new ToolCallRequest("skill", "read_skill", 2, skillArguments))).build();
        List<Message> messages = List.of(ai, skill, local, remote,
                AiMessageEntity.builder().text("done").build());
        int localArgumentTokens = tokenizer.countText(localArguments);
        int skillArgumentTokens = tokenizer.countText(skillArguments);
        int total = tokenizer.count(List.of(skill, local, remote)) + localArgumentTokens + skillArgumentTokens;

        DocumentElement<ToolAuditDocument> toolAudit = auditor.analysis(execution(messages)).toolTokens();

        assertEquals(AuditStatus.SUCCESS, toolAudit.getStatus());
        assertEquals(total, toolAudit.getTokenMeta().toolTokens());
        assertEquals(total / 1000.0, toolAudit.getRatioByMaxRange());
        assertEquals(Map.of("MCP", new ToolElement(localArgumentTokens,
                tokenizer.countText(local.getToolOutput()), tokenizer.count(local) + localArgumentTokens)),
                toolAudit.getTokenMeta().tokenDetails());
        assertEquals(new ToolElement(0, tokenizer.countText(remote.getToolOutput()), tokenizer.count(remote)),
                toolAudit.getTokenMeta().mcpDetail().getTokenMeta());
        assertEquals(new ToolElement(skillArgumentTokens, tokenizer.countText(skill.getToolOutput()),
                tokenizer.count(skill) + skillArgumentTokens), toolAudit.getTokenMeta().skillDetail().getTokenMeta());
        assertEquals(tokenizer.count(remote) / 1000.0, toolAudit.getTokenMeta().mcpDetail().getRatioByMaxRange());
        assertEquals((tokenizer.count(skill) + skillArgumentTokens) / 1000.0,
                toolAudit.getTokenMeta().skillDetail().getRatioByMaxRange());
    }

    @Test
    void matchesRepeatedCallIdsToTheirOwnRound() {
        DefaultTokenAuditor auditor = auditor(new DefaultTokenizer());
        var first = AiMessageEntity.builder().toolCalls(List.of(
                new ToolCallRequest("same", "read", 0, "abc"))).build();
        var second = AiMessageEntity.builder().toolCalls(List.of(
                new ToolCallRequest("same", "read", 0, "abcdef"))).build();
        TokenAuditDocument audit = auditor.analysis(execution(List.of(first,
                ToolMessageEntity.builder().id("same").name("read").toolOutput("one").build(), second,
                ToolMessageEntity.builder().id("same").name("read").toolOutput("two").build())));
        DocumentElement<ToolAuditDocument> result = audit.toolTokens();

        assertEquals(AuditStatus.SUCCESS, result.getStatus());
        assertEquals(new ToolElement(3, 2, 5), result.getTokenMeta().tokenDetails().get("read"));
        assertEquals(5, result.getTokenMeta().toolTokens());
        assertEquals(2, audit.assistantTokens().getTokenMeta());
        assertEquals(7, audit.assistantTokens().getTokenMeta() + result.getTokenMeta().toolTokens());
        assertEquals("abc", first.getToolCalls().getFirst().arguments());
        assertEquals("abcdef", second.getToolCalls().getFirst().arguments());
    }

    @Test
    void retainsArgumentTokensWhenTheToolHasNoResultYet() {
        DefaultTokenAuditor auditor = auditor(new DefaultTokenizer());
        AiMessageEntity request = AiMessageEntity.builder().toolCalls(List.of(
                new ToolCallRequest("pending", "read", 0, "abcdef"))).build();

        TokenAuditDocument audit = auditor.analysis(execution(List.of(request)));

        assertCount(audit.assistantTokens(), 1);
        assertEquals(2, audit.toolTokens().getTokenMeta().toolTokens());
        assertTrue(audit.toolTokens().getTokenMeta().tokenDetails().isEmpty());
    }

    @Test
    void reportsMissingCallsInsteadOfCountingUnknownInputAsZero() {
        DefaultTokenAuditor auditor = auditor(new DefaultTokenizer());
        TokenAuditDocument audit = auditor.analysis(execution(List.of(
                ToolMessageEntity.builder().id("missing").name("read").toolOutput("result").build())));

        assertEquals(AuditStatus.FAILED, audit.toolTokens().getStatus());
        assertTrue(audit.toolTokens().getAuditDes().contains("Missing tool call"));
        assertEquals(AuditStatus.SUCCESS, audit.assistantTokens().getStatus());
    }

    @Test
    void distinguishesZeroMissingDataAndFailedEstimates() {
        var tokenizer = new DefaultTokenizer() {
            @Override
            public ContextUsageMetric usage(List<Message> messages, List<com.summit.core.tool.ToolDefinition<?>> tools, Integer maxTokens) {
                if (!messages.isEmpty() && messages.getFirst() instanceof UserMessageEntity) {
                    throw new IllegalStateException("estimate failed");
                }
                return super.usage(messages, tools, maxTokens);
            }
        };
        DefaultTokenAuditor auditor = auditor(tokenizer);

        DocumentElement<Integer> empty = auditor.analysis(execution(List.of())).userTokens();
        assertEquals(AuditStatus.SUCCESS, empty.getStatus());
        assertEquals(0, empty.getTokenMeta());

        TokenAuditDocument missing = auditor.analysis(execution(null));
        assertEquals(AuditStatus.NO_DATA, missing.userTokens().getStatus());
        assertEquals(AuditStatus.NO_DATA, missing.toolTokens().getStatus());
        assertNull(missing.userTokens().getTokenMeta());

        TokenAuditDocument audit = auditor.analysis(execution(List.of(UserMessageEntity.from("task"))));
        assertEquals(AuditStatus.FAILED, audit.userTokens().getStatus());
        assertEquals("estimate failed", audit.userTokens().getAuditDes());
        assertNull(audit.userTokens().getTokenMeta());
        assertEquals(AuditStatus.SUCCESS, audit.systemTokens().getStatus());
        assertEquals(AuditStatus.SUCCESS, audit.toolTokens().getStatus());
    }

    @Test
    void countsOnlyWhitelistedDefinitionsWithoutIncludingMessageHistory() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        ToolDefinition<ToolExecutor> allowed = definition("lookup");
        ToolDefinition<ToolExecutor> excluded = definition("excluded");
        DefaultTokenAuditor auditor = new DefaultTokenAuditor(tokenizer,
                new ToolRegistry(List.of(allowed, excluded)));
        Execution execution = execution(List.of(UserMessageEntity.from("long history ".repeat(1000))));
        execution.getAgentRequest().getToolSpec().setToolList(List.of("lookup"));

        TokenAuditDocument audit = auditor.analysis(execution);
        DocumentElement<Integer> definitions = audit.otherTokens().toolDefinitionTokens();
        int expected = tokenizer.count(List.of(), List.of(allowed));

        assertTrue(expected > 0);
        assertEquals(AuditStatus.SUCCESS, definitions.getStatus());
        assertEquals(expected, definitions.getTokenMeta());
        assertEquals(expected / 1000.0, definitions.getRatioByMaxRange());
        assertEquals(0, audit.otherTokens().mcpToolDefinitionTokens().getTokenMeta());
        execution.setMessages(List.of(UserMessageEntity.from("short")));
        assertEquals(expected, auditor.analysis(execution).otherTokens().toolDefinitionTokens().getTokenMeta());
        execution.getAgentRequest().getToolSpec().setToolList(List.of());
        assertEquals(tokenizer.count(List.of(), List.of()),
                auditor.analysis(execution).otherTokens().toolDefinitionTokens().getTokenMeta(),
                "an empty whitelist declares no static tool, so nothing is billed here");
    }

    /** The auditor reads the request window per analysis, so a revision rescales the very next report. */
    @Test
    void aWindowRevisedAfterAnAuditRescalesTheNextReport() {
        DefaultTokenizer tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        DefaultTokenAuditor auditor = auditor(tokenizer);
        Execution execution = execution(List.of(UserMessageEntity.from("task " + "x".repeat(500))));
        int userTokens = auditor.analysis(execution).userTokens().getTokenMeta();
        assertEquals(userTokens / 1000.0, auditor.analysis(execution).userTokens().getRatioByMaxRange());

        execution.getAgentRequest().getContextSpec().setContextWindow(
                ContextWindow.builder().inputTokens(2_000).build());

        assertEquals(userTokens / 2000.0, auditor.analysis(execution).userTokens().getRatioByMaxRange(),
                "the next audit bills against the revised input budget");
    }

    /**
     * The gateway is an ordinary static definition: exposed by the lookup entry's whitelist, billed
     * exactly like any other tool, while the remote bucket stays empty 鈥?a remote tool's schema is
     * paid for inside a lookup result, i.e. in the tool messages.
     */
    @Test
    void theGatewayIsCountedAsAStaticDefinitionAndRemoteToolsAreNotBilledAsDefinitions() {
        ToolDefinition<ToolExecutor> gateway = definition(McpToolGateway.NAME);
        DefaultTokenizer tokenizer = new DefaultTokenizer(new OpenAiTokenizer());
        DefaultTokenAuditor auditor = new DefaultTokenAuditor(tokenizer, new ToolRegistry(List.of(gateway)));
        Execution execution = execution(List.of(UserMessageEntity.from("task")));
        execution.getAgentRequest().getToolSpec().setToolList(List.of(McpToolGateway.NAME));

        TokenAuditDocument audit = auditor.analysis(execution);

        assertCount(audit.otherTokens().toolDefinitionTokens(),
                tokenizer.count(List.of(), List.of(gateway)));
        assertCount(audit.otherTokens().mcpToolDefinitionTokens(), 0);
    }

    private DefaultTokenAuditor auditor(DefaultTokenizer tokenizer) {
        return new DefaultTokenAuditor(tokenizer, new ToolRegistry(List.of()));
    }

    private Execution execution(List<Message> messages) {
        // The audit reports each bucket as a ratio of the window the request states.
        return Execution.builder().agentRequest(AgentRequest.builder().contextSpec(ContextSpec.builder()
                        .context(messages).contextWindow(ContextWindow.builder().inputTokens(1000).build()).build()).build())
                .messages(messages).build();
    }

    private ToolDefinition<ToolExecutor> definition(String name) {
        return definition(name, "Find a file");
    }

    private ToolDefinition<ToolExecutor> definition(String name, String description) {
        return ToolDefinition.<ToolExecutor>builder().id(name).name(name).description(description)
                .parametersJsonSchema("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}")
                .maxOutput(64).timeout(5L).concurrentPolicy(ConcurrentPolicy.CONCURRENT).hasSideEffects(false)
                .executor(ignored -> ToolExecuteResult.success("ok")).build();
    }
}
