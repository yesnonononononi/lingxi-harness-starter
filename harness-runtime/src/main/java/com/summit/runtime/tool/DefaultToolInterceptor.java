package com.summit.runtime.tool;

import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.interceptor.InvocationContext;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolInterceptor;
import com.summit.core.tool.ToolOutputTruncationTicket;
import com.summit.core.tool.ToolResultType;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class DefaultToolInterceptor implements ToolInterceptor {
    private final Tokenizer tokenizer;

    /**
     * Hands this call its truncation ticket. An interceptor that needs the full output consumes it
     * there; anything that has to refuse a call still belongs to a
     * {@link com.summit.core.tool.ToolExecutionPolicy}.
     */
    @Override
    public void pre(InvocationContext<ToolExecution> invocationContext) {
        ToolExecution toolExecution = invocationContext.getContext();
        ToolDefinition<?> toolDefinition = toolExecution.getToolDefinition();
        toolExecution.attachTruncationTicket(new ToolOutputTruncationTicket(
                this.tokenizer, toolDefinition.maxOutput(), toolDefinition.outputTruncation()));
    }

    @Override
    public void after(InvocationContext<ToolExecution> invocationContext, Object result) {

        ToolExecution toolExecution = invocationContext.getContext();

        if (result instanceof ToolExecuteResult toolExecuteResult) {

            // A compaction result IS the summary: cutting it in half leaves an unbalanced JSON that
            // can no longer be resolved, so the context is never rebuilt, never shrinks, and the
            // agent loop calls compact_context again (and pays the compact model) on every round.
            if (toolExecuteResult.getToolResultType() == ToolResultType.CONTEXT_COMPACT) {
                return;
            }

            String toolOutput = toolExecuteResult.getToolOutput();

            // A consumed ticket settles the output instead of re-estimating it: an interceptor that
            // already truncated the same text leaves its frozen result here, and a rewrite in
            // between is caught by the digest and truncated again. Without a ticket — no pre() ran —
            // the budget is applied right here, exactly as before the ticket existed.
            TruncatedText clipped = toolExecution.truncationTicket()
                    .map(ticket -> ticket.resolveFinal(toolOutput))
                    .orElseGet(() -> {
                        ToolDefinition<?> toolDefinition = toolExecution.getToolDefinition();
                        return this.tokenizer.truncate(
                                toolOutput, toolDefinition.maxOutput(), toolDefinition.outputTruncation());
                    });
            toolExecuteResult.setToolOutput(clipped.text());
            if (clipped.truncated()) {
                toolExecuteResult.setOutputTruncated(true);
            }

        }
    }

    @Override
    public Integer order() {
        return OUTERMOST;
    }
}
