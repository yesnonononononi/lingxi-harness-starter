package com.summit.runtime.tool;

import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.ToolArgumentContract;
import com.summit.core.tool.ToolArgumentsContract;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutor;

import java.util.List;

/**
 * Refuses a call whose arguments break a contract the tool's own schema declares, before the
 * executor and its timeout start.
 *
 * <p>A schema constraint is a promise only the framework can keep: the model was shown
 * {@code required}, {@code type}, {@code enum}/{@code const}, length and numeric bounds, collection
 * bounds, item types and {@code additionalProperties: false}, and nothing on its side enforces any
 * of them. The rules live in {@link ToolArgumentContract} and {@link ToolArgumentsContract}, read back
 * from that same schema; this interceptor decides what a violation means for the caller. The verdict
 * is a {@link ToolExecuteResult} returned from {@link #onBeforeToolExecution}, which is what makes the
 * violation a rejected call rather than a failed execution that already entered the tool's timeout.</p>
 */
public class ToolArgumentContractInterceptor implements LoopInterceptor {

    /**
     * Answered before every other interceptor that decides something about a call.
     *
     * <p>A malformed call is not a decision anyone should be asked to make: application interceptors
     * typically spend the user's attention — an approval card for an out-of-workspace write, for
     * instance — while a call that breaks its own schema can be refused outright. Running last made
     * that card appear and then, once approved, the call fail on arguments that were already
     * invalid, so the user approved something that could never run. Sorting is ascending and the
     * first refusal ends the phase, which is why the earliest order behind the outermost interceptor
     * is the correct one rather than a numbered band an application might also pick.</p>
     */
    @Override
    public int order() {
        return OUTERMOST + 1;
    }

    @Override
    public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
        ToolDefinition<? extends ToolExecutor> tool = call.getToolDefinition();
        List<String> violations = tool.argumentViolations(call.getArgs());
        if (violations.isEmpty()) {
            return null;
        }
        return ToolExecuteResult.err("Tool '" + tool.name() + "' arguments break its declared contract: "
                + String.join("; ", violations) + ". Correct the arguments and call the tool again.");
    }
}
