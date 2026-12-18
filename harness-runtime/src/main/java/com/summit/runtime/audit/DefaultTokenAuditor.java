package com.summit.runtime.audit;

import com.summit.core.agent.Execution;
import com.summit.core.audit.AuditStatus;
import com.summit.core.audit.DocumentElement;
import com.summit.core.audit.TokenAuditor;
import com.summit.core.audit.token.OtherTokens;
import com.summit.core.audit.token.TokenAuditDocument;
import com.summit.core.audit.token.tool.ToolAuditDocument;
import com.summit.core.compact.ContextUsageMetric;
import com.summit.core.compact.Tokenizer;
import com.summit.core.conversation.message.Message;
import com.summit.core.conversation.message.MessageType;
import com.summit.core.conversation.message.content.Content;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolRegistry;
import com.summit.core.tool.ToolVisibility;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

@Slf4j
public class DefaultTokenAuditor implements TokenAuditor {
    public static final String MEMORY_LABEL = "MEMORY";
    public static final String DYNAMIC_CONTEXT_LABEL = "DYNAMIC_CONTEXT";
    public static final String ATTACHMENT_LABEL = "ATTACHMENT";
    public static final String MCP_DEF_LABEL = "MCP_TOOL_DEFINITION";
    public static final String TOOL_DEF_LABEL = "TOOL_DEFINITION";

    @Getter
    private final String UNKNOW_TOOL = ToolTokenAuditor.UNKNOWN_TOOL;
    private final Tokenizer tokenizer;
    private final ToolRegistry toolRegistry;
    private final ToolTokenAuditor toolAuditor;

    public DefaultTokenAuditor(Tokenizer tokenizer, ToolRegistry toolRegistry) {
        this.tokenizer = tokenizer;
        this.toolRegistry = toolRegistry;
        this.toolAuditor = new ToolTokenAuditor(tokenizer);
    }

    @Override
    public TokenAuditDocument analysis(Execution execution) {
        // One read per audit: every share in the document is computed against the window in force now.
        int budget = execution.contextWindow().inputTokens();
        AuditContext context = AuditContext.fromHistory(Objects.requireNonNull(execution).getMessages());
        boolean hasHistory = context.hasHistory();

        DocumentElement<Integer> assistant = runAudit(MessageType.AI.name(), hasHistory,
                () -> estimateMessages(context.assistantMessages(), budget));

        DocumentElement<Integer> user = runAudit(MessageType.USER.name(), hasHistory,
                () -> estimateMessages(context.userMessages(), budget));

        DocumentElement<Integer> system = runAudit(MessageType.SYSTEM.name(), hasHistory,
                () -> estimateMessages(context.systemMessages(), budget));

        DocumentElement<ToolAuditDocument> tools = runAudit(MessageType.TOOL.name(), hasHistory,
                () -> toolAuditor.audit(context, budget));

        OtherTokens otherTokens = resolveOtherTokens(execution, context, budget);

        TokenAuditDocument result = new TokenAuditDocument(assistant, user, tools, system, otherTokens);

        result.calcRatioByTotal();

        return result;
    }

    private DocumentElement<Integer> estimateMessages(List<Message> messages, int budget) {
        ContextUsageMetric usage = tokenizer.usage(messages, List.of(), budget);
        if (usage == null) {
            return DocumentElement.<Integer>builder().status(AuditStatus.NO_DATA).build();
        }
        return DocumentElement.<Integer>builder()
                .tokenMeta(usage.tokenCount())
                .ratioByMaxRange(usage.ratio())
                .status(AuditStatus.SUCCESS)
                .build();
    }

    private OtherTokens resolveOtherTokens(Execution execution, AuditContext context, int budget) {
        DefinitionAudits definitions = auditDefinitions(execution, budget);
        // The per-round block is its own bucket: it is neither the application's system prompt nor
        // something the user typed, and folding it into either one is what made the numbers lie.
        DocumentElement<Integer> dynamicContext = runAudit(DYNAMIC_CONTEXT_LABEL, context.hasHistory(),
                () -> estimateMessages(context.dynamicContextMessages(), budget));

        List<DocumentElement<Integer>> sections = resolveDynamicSections(context, budget);

        DocumentElement<Integer> memory = runAudit(MEMORY_LABEL, true, () -> auditMemory(sections));

        DocumentElement<Integer> attachments = runAudit(ATTACHMENT_LABEL, context.hasHistory(),
                () -> auditAttachments(context.attachments(), budget));

        return new OtherTokens(definitions.registered(), definitions.mcp(), dynamicContext, memory, sections, attachments);
    }

    private List<DocumentElement<Integer>> resolveDynamicSections(AuditContext context, int budget) {
        if (!context.hasHistory()) {
            return List.of();
        }
        List<DocumentElement<Integer>> sections = new ArrayList<>();
        for (AuditContext.DynamicSectionSpan span : context.dynamicContextSections()) {
            sections.add(runAudit(span.kind().name(), true,
                    () -> countOf(tokenizer.countText(span.body()), budget)));
        }
        return sections;
    }

    private DocumentElement<Integer> auditMemory(List<DocumentElement<Integer>> sections) {
        // The very element counted for the MEMORY slice: one source, one number, no re-derivation
        // from the request — that path drifted whenever the request and the message disagreed.
        return sections.stream()
                .filter(element -> MEMORY_LABEL.equals(element.getType()))
                .findFirst()
                .orElseGet(this::zeroOf);
    }

    private DefinitionAudits auditDefinitions(Execution execution, int budget) {
        List<? extends ToolDefinition<?>> registered;
        List<String> allowed;
        try {
            registered = toolRegistry.getToolDefinitionList();
            allowed = execution.getAgentRequest().toolSpecOrDefault().getToolList();
        } catch (Exception failure) {
            return new DefinitionAudits(failed(TOOL_DEF_LABEL, failure), failed(MCP_DEF_LABEL, failure));
        }

        // No remote tool is ever declared on its own: every one is called through the gateway, which
        // is a registered definition. Remote schemas are paid for inside lookup results, i.e. in the
        // tool messages, so the remote definition bucket is empty by construction.
        return new DefinitionAudits(
                runAudit(TOOL_DEF_LABEL, true,
                        () -> countDefinitions(ToolVisibility.select(registered, allowed), budget)),
                zeroOf());
    }

    private DocumentElement<Integer> countDefinitions(List<ToolDefinition<?>> definitions, int budget) {
        return countOf(tokenizer.count(List.of(), new ArrayList<>(definitions)), budget);
    }

    private DocumentElement<Integer> auditAttachments(List<Content> attachments, int budget) {
        int count = 0;
        for (Content attachment : attachments) {
            count += tokenizer.count(Objects.requireNonNull(attachment, "User content part must not be null"));
        }
        return countOf(count, budget);
    }

    /** A zero-token slice with an explicit zero share, so it never claims a part of the window. */
    private DocumentElement<Integer> zeroOf() {
        return DocumentElement.<Integer>builder()
                .ratioByMaxRange(0d)
                .status(AuditStatus.SUCCESS)
                .tokenMeta(0)
                .build();
    }

    private DocumentElement<Integer> countOf(int count, int budget) {
        return DocumentElement.<Integer>builder()
                .ratioByMaxRange(count / (double) budget)
                .status(AuditStatus.SUCCESS)
                .tokenMeta(count)
                .build();
    }

    private <T> DocumentElement<T> runAudit(String type, boolean hasData, Callable<DocumentElement<T>> callable) {
        if (!hasData) {
            return DocumentElement.<T>builder().type(type).status(AuditStatus.NO_DATA).build();
        }
        try {
            DocumentElement<T> result = callable.call();
            result.setType(type);
            return result;
        } catch (Exception failure) {
            return failed(type, failure);
        }
    }

    private <T> DocumentElement<T> failed(String type, Exception failure) {
        log.error("Failed to conduct the audit, type: {}", type, failure);
        return DocumentElement.<T>builder()
                .type(type)
                .status(AuditStatus.FAILED)
                .auditDes(failure.getMessage())
                .build();
    }

    private record DefinitionAudits(DocumentElement<Integer> registered, DocumentElement<Integer> mcp) {}
}
