package com.summit.runtime.tool;

import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.interceptor.InvocationContext;
import com.summit.core.tool.OutputTruncation;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolInterceptor;
import com.summit.core.tool.ToolResultType;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class DefaultToolInterceptor implements ToolInterceptor {
    private final Tokenizer tokenizer;

    /**
     * Nothing to do before the call: this interceptor only bounds the output. Anything that has to
     * refuse a call belongs to a {@link com.summit.core.tool.ToolExecutionPolicy}.
     */
    @Override
    public void pre(InvocationContext<ToolExecution> invocationContext) {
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
            Integer maxOutput = toolExecution.getToolDefinition().maxOutput();
            OutputTruncation truncation = toolExecution.getToolDefinition().outputTruncation();

            TruncatedText clipped = this.tokenizer.truncate(toolOutput, maxOutput, truncation);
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
