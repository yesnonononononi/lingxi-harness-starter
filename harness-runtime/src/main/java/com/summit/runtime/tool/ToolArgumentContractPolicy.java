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

    /**
     * Answered before every other policy in the chain.
     *
     * <p>A malformed call is not a decision anyone should be asked to make: application policies
     * typically spend the user's attention — an approval card for an out-of-workspace write, for
     * instance — while a call that breaks its own schema can be refused outright. Running last made
     * that card appear and then, once approved, the call fail on arguments that were already
     * invalid, so the user approved something that could never run. Sorting is ascending and the
     * first policy that answers ends the admission, which is why the earliest possible order is the
     * correct one rather than a numbered band an application policy might also pick.</p>
     */
    @Override
    public int order() {
        return Integer.MIN_VALUE;
    }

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
