package com.summit.runtime.tool;

import com.summit.core.tool.*;

import java.util.List;

/**
 * Rejects a call that failed to supply a parameter its own schema declares required, before the
 * executor and its timeout start.
 *
 * <p>The rule itself lives on {@link ToolDefinition#missingRequiredArgs(String)}; this policy only
 * decides what a violation means for the caller. It is a {@link ToolExecutionPolicy} rather than a
 * {@code ToolInterceptor}: a {@code pre} hook cannot return a result, so a violation raised there
 * would enter the interceptor chain and the tool's timeout and surface as a failed execution
 * instead of a rejected call — and the same rule would then live in two places and drift apart.</p>
 */
public class ToolArgumentValidatorPolicy implements ToolExecutionPolicy {
    @Override
    public ToolExecuteResult beforeExecution(ToolExecution execution) {
        String args = execution.getArgs();
        ToolDefinition<? extends ToolExecutor> tool = execution.getToolDefinition();
        List<String> missingRequiredArgs = tool.missingRequiredArgs(args);
        if (missingRequiredArgs.isEmpty()) {
            return null;
        }
        return ToolExecuteResult.err("Tool '" + tool.name() + "' is missing required argument(s): "
                + String.join(", ", missingRequiredArgs) + ". Provide them with non-empty values.");
    }
}
