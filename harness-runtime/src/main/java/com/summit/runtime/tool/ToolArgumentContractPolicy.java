package com.summit.runtime.tool;

import com.summit.core.tool.*;

import java.util.List;

/**
 * Rejects a call whose arguments break a contract the tool's own schema declares, before the
 * executor and its timeout start.
 *
 * <p>A schema constraint is a promise only the framework can keep: the model was shown
 * {@code required}, {@code type}, {@code enum}/{@code const}, length and numeric bounds, collection
 * bounds, item types and {@code additionalProperties: false}, and nothing on its side enforces any
 * of them. The rules live in {@link ToolArgumentContract} and {@link ToolArgumentsContract}, read back
 * from that same schema; this policy decides what a violation means for the caller. It is a
 * {@link ToolExecutionPolicy} rather than a {@code ToolInterceptor} because a {@code pre} hook cannot
 * return a result — a violation raised there would enter the interceptor chain and the tool's timeout
 * and surface as a failed execution instead of a rejected call.</p>
 */
public class ToolArgumentContractPolicy implements ToolExecutionPolicy {
    @Override
    public ToolExecuteResult beforeExecution(ToolExecution execution) {
        ToolDefinition<? extends ToolExecutor> tool = execution.getToolDefinition();
        List<String> violations = tool.argumentViolations(execution.getArgs());
        if (violations.isEmpty()) {
            return null;
        }
        return ToolExecuteResult.err("Tool '" + tool.name() + "' arguments break its declared contract: "
                + String.join("; ", violations) + ". Correct the arguments and call the tool again.");
    }
}
