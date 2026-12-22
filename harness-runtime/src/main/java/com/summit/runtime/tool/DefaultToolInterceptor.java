package com.summit.runtime.tool;

import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolOutputTruncationTicket;
import com.summit.core.tool.ToolResultType;
import lombok.RequiredArgsConstructor;

/**
 * Applies {@code ToolDefinition.maxOutput} to what a tool returned.
 *
 * <p>Declared at {@link LoopInterceptor#OUTERMOST}: it is the first interceptor to see a call
 * before its executor runs, so every other interceptor can consume the truncation ticket it hands
 * out, and the last to see the result, so it settles the output every other interceptor has
 * finished with. A context-compaction result is exempt — it is the summary itself.</p>
 */
@RequiredArgsConstructor
public class DefaultToolInterceptor implements LoopInterceptor {
    private final Tokenizer tokenizer;

    /**
     * Hands this call its truncation ticket. An interceptor that needs the full output consumes it
     * in its own {@link #onAfterToolExecution}: anything that has to refuse a call returns a result
     * from {@link #onBeforeToolExecution} instead.
     */
    @Override
    public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
        ToolDefinition<?> toolDefinition = call.getToolDefinition();
        call.attachTruncationTicket(new ToolOutputTruncationTicket(
                this.tokenizer, toolDefinition.maxOutput(), toolDefinition.outputTruncation()));
        return null;
    }

    @Override
    public void onAfterToolExecution(ToolExecution call, ToolExecuteResult result) {
        if (result == null) {
            return;
        }
        // A compaction result IS the summary: cutting it in half leaves an unbalanced JSON that
        // can no longer be resolved, so the context is never rebuilt, never shrinks, and the
        // agent loop calls compact_context again (and pays the compact model) on every round.
        if (result.getToolResultType() == ToolResultType.CONTEXT_COMPACT) {
            return;
        }

        String toolOutput = result.getToolOutput();

        // A consumed ticket settles the output instead of re-estimating it: an interceptor that
        // already truncated the same text leaves its frozen result here, and a rewrite in
        // between is caught by the digest and truncated again. Without a ticket — no before hook
        // ran — the budget is applied right here.
        TruncatedText clipped = call.truncationTicket()
                .map(ticket -> ticket.resolveFinal(toolOutput))
                .orElseGet(() -> {
                    ToolDefinition<?> toolDefinition = call.getToolDefinition();
                    return this.tokenizer.truncate(
                            toolOutput, toolDefinition.maxOutput(), toolDefinition.outputTruncation());
                });
        result.setToolOutput(clipped.text());
        if (clipped.truncated()) {
            result.setOutputTruncated(true);
        }
    }

    @Override
    public int order() {
        return OUTERMOST;
    }
}
