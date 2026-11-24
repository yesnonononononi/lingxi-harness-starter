package com.summit.core.audit.token;

import com.summit.core.audit.AuditStatus;
import com.summit.core.audit.DocumentElement;
import com.summit.core.audit.token.tool.ToolAuditDocument;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TokenAuditDocumentTest {

    @Test
    void totalCountsTheMemorySliceOnceEvenThoughItSitsInsideTheDynamicContext() {
        // memory is a slice of the per-round block, not a bucket next to it: 40 + 100 would inflate
        // the denominator and shrink every share below.
        TokenAuditDocument document = document(element("ASSISTANT", 20), element("USER", 30),
                toolElement(60), element("SYSTEM", 50),
                new OtherTokens(element("TOOL_DEFINITION", 10), element("MCP_TOOL_DEFINITION", 0),
                        element("DYNAMIC_CONTEXT", 100), element("MEMORY", 40), List.of(), element("ATTACHMENT", 5)));

        assertEquals(275, document.totalTokens());
        document.calcRatioByTotal();

        assertEquals(20 / 275.0, document.assistantTokens().getRatioByTotal());
        assertEquals(30 / 275.0, document.userTokens().getRatioByTotal());
        assertEquals(60 / 275.0, document.toolTokens().getRatioByTotal());
        assertEquals(50 / 275.0, document.systemTokens().getRatioByTotal());
        OtherTokens other = document.otherTokens();
        assertEquals(10 / 275.0, other.toolDefinitionTokens().getRatioByTotal());
        assertEquals(100 / 275.0, other.dynamicContextTokens().getRatioByTotal());
        assertEquals(40 / 275.0, other.memoryTokens().getRatioByTotal(),
                "a slice still reports its own share, it just does not add to the total");
        assertEquals(5 / 275.0, other.attachmentTokens().getRatioByTotal(),
                "non-text attachments occupy the context like anything else");
    }

    @Test
    void unmeasuredSlicesCountAsNothingInsteadOfBreakingTheWholeReport() {
        // Every case the auditor exists for: no history, a failed estimate, a missing tool call.
        DocumentElement<Integer> noData = DocumentElement.<Integer>builder()
                .type("ASSISTANT").status(AuditStatus.NO_DATA).build();
        DocumentElement<Integer> failed = DocumentElement.<Integer>builder()
                .type("TOOL").status(AuditStatus.FAILED).auditDes("estimate failed").build();
        TokenAuditDocument document = document(noData, element("USER", 40), failedTool(), null,
                new OtherTokens(null, null, null, element("MEMORY", 10), null, null));

        assertEquals(40, document.totalTokens());
        assertDoesNotThrow(document::calcRatioByTotal);

        assertEquals(1.0, document.userTokens().getRatioByTotal());
        assertEquals(0.0, noData.getRatioByTotal(), "an unmeasured slice keeps a zero share");
        assertEquals(0.0, failed.getRatioByTotal());
        assertEquals(10 / 40.0, document.otherTokens().memoryTokens().getRatioByTotal(),
                "the slice still reports its own share while the block it belongs to is unmeasured");
    }

    @Test
    void zeroTotalLeavesEveryShareAtZeroInsteadOfDividingByIt() {
        TokenAuditDocument document = document(element("ASSISTANT", 0), element("USER", 0), toolElement(0),
                element("SYSTEM", 0), new OtherTokens(element("TOOL_DEFINITION", 0), null,
                        element("DYNAMIC_CONTEXT", 0), element("MEMORY", 0), List.of(), element("ATTACHMENT", 0)));

        assertEquals(0, document.totalTokens());
        assertDoesNotThrow(document::calcRatioByTotal);

        assertEquals(0.0, document.userTokens().getRatioByTotal());
        assertEquals(0.0, document.otherTokens().dynamicContextTokens().getRatioByTotal());
    }

    @Test
    void sectionSlicesShareTheSameDenominatorAsTheirParentBlock() {
        DocumentElement<Integer> skill = element("SKILL", 25);
        TokenAuditDocument document = document(element("ASSISTANT", 0), element("USER", 0), toolElement(0),
                element("SYSTEM", 0), new OtherTokens(null, null, element("DYNAMIC_CONTEXT", 75),
                        element("MEMORY", 25), List.of(skill), null));

        document.calcRatioByTotal();

        assertEquals(75, document.totalTokens());
        assertEquals(1.0, document.otherTokens().dynamicContextTokens().getRatioByTotal());
        assertEquals(25 / 75.0, skill.getRatioByTotal());
        assertEquals(25 / 75.0, document.otherTokens().memoryTokens().getRatioByTotal());
    }

    @Test
    void aMissingOtherTokensBucketStillLeavesTheTopLevelShares() {
        TokenAuditDocument document = document(element("ASSISTANT", 10), element("USER", 30), toolElement(0),
                element("SYSTEM", 0), null);

        document.calcRatioByTotal();

        assertEquals(0.25, document.assistantTokens().getRatioByTotal());
        assertEquals(0.75, document.userTokens().getRatioByTotal());
    }

    private static TokenAuditDocument document(DocumentElement<Integer> assistant,
                                               DocumentElement<Integer> user,
                                               DocumentElement<ToolAuditDocument> tools,
                                               DocumentElement<Integer> system,
                                               OtherTokens otherTokens) {
        return new TokenAuditDocument(assistant, user, tools, system, otherTokens);
    }

    /** The tool bucket of a run whose call/result pairing broke, i.e. meta never got built. */
    private static DocumentElement<ToolAuditDocument> failedTool() {
        return DocumentElement.<ToolAuditDocument>builder()
                .type("TOOL").status(AuditStatus.FAILED).auditDes("Missing tool call").build();
    }

    private static DocumentElement<Integer> element(String type, int tokens) {
        return DocumentElement.<Integer>builder()
                .type(type).status(AuditStatus.SUCCESS).tokenMeta(tokens).build();
    }

    private static DocumentElement<ToolAuditDocument> toolElement(int tokens) {
        return DocumentElement.<ToolAuditDocument>builder()
                .type("TOOL")
                .status(AuditStatus.SUCCESS)
                .tokenMeta(new ToolAuditDocument(tokens, null, null, Map.of()))
                .build();
    }
}
