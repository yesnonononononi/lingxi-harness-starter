package com.summit.core.tool;

import lombok.NonNull;

/**
 * Ends the execution loop: the framework entry a model can always use to say it is done.
 *
 * <p>The call itself is the signal. The executor reads no argument and returns a result carrying
 * {@link ToolResultType#FINISH}, which the loop acts on after committing the round; nothing here
 * does work, so a model with nothing left to do ends the run by calling this entry.</p>
 *
 * <p><b>Why it lives in {@code harness-core}.</b> Ending a run is the loop's own contract, not an
 * optional kernel-tool capability. The definition is therefore a framework constant:
 * {@link ToolVisibility} declares it every round even when no registry holds a definition (the bean
 * may be excluded, replaced or removed), and {@link ToolExecuteCommand#resolve} resolves it for
 * execution under the same rule. "The model can always end the run" then stays independent of what
 * an application wired.</p>
 *
 * <p><b>Batch contract.</b> The entry is declared {@link ToolExecutionMode#EXCLUSIVE}: a batch that
 * also names another tool, or names this entry more than once, refuses this call instead of ending
 * the run.
 * The schema root deliberately leaves {@code additionalProperties} open and requires nothing, so a
 * call with {@code {}} or with stray text is never refused by the argument contract — a model that
 * is done must reach the executor, not be sent back to work.</p>
 */
public final class ExecutionFinishTool implements ToolExecutor {

    /** Tool name; the loop recognizes the finish request through the result this executor returns. */
    public static final String NAME = KernelTools.EXECUTION_FINISH;

    /** What the model reads back as the output of the call that ended the run. */
    public static final String OUTPUT = "Execution finished. No further rounds will run in this execution.";

    private static final String DESCRIPTION = """
            End the current execution. Call this tool with no arguments once the task is complete and
            nothing remains to be done: the run stops after this round is recorded and no further
            model round runs. It must be the only call of its tool batch — a batch that also calls
            another tool, or calls this tool more than once, rejects this call. Keep calling other
            tools while work is still pending.
            """;

    private static final ExecutionFinishTool EXECUTOR = new ExecutionFinishTool();

    private static final ToolDefinition<ToolExecutor> DEFINITION = ToolDefinition.<ToolExecutor>builder()
            .executor(EXECUTOR)
            .id(NAME)
            .name(NAME)
            .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
            .hasSideEffects(false)
            .executionMode(ToolExecutionMode.EXCLUSIVE)
            .description(DESCRIPTION)
            .parametersJsonSchema("""
                    {
                      "type": "object",
                      "properties": {}
                    }
                    """)
            // The answer is one fixed sentence; the budget exists because every definition declares one.
            .maxOutput(1_000)
            .timeout(1_000L)
            .build();

    private ExecutionFinishTool() {
    }

    /**
     * The framework's definition of this entry. One instance serves every round, so a run's
     * declarations stay equal to the previous round's and the prompt prefix cache survives.
     */
    public static ToolDefinition<ToolExecutor> definition() {
        return DEFINITION;
    }

    @Override
    public boolean requiresWorkspace() {
        return false;
    }

    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution toolExecution) {
        return ToolExecuteResult.finish(OUTPUT);
    }
}
