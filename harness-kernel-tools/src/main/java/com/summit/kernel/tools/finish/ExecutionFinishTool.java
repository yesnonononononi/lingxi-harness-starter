package com.summit.kernel.tools.finish;

import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutor;
import lombok.NonNull;

/**
 * Ends the current execution loop.
 *
 * <p>The call itself is the signal: the result carries {@link com.summit.core.tool.ToolResultType#FINISH},
 * which the loop acts on after committing the round. The executor therefore reads no argument and
 * does no work — a model that has nothing left to do says so by calling this entry.
 */
public class ExecutionFinishTool implements ToolExecutor {

    /** Tool name; the loop recognizes the finish request through the result this executor returns. */
    public static final String NAME = KernelTools.EXECUTION_FINISH;

    /** What the model reads back as the output of the call that ended the run. */
    public static final String OUTPUT = "Execution finished. No further rounds will run in this execution.";

    @Override
    public boolean requiresWorkspace() {
        return false;
    }

    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution toolExecution) {
        return ToolExecuteResult.finish(OUTPUT);
    }
}
