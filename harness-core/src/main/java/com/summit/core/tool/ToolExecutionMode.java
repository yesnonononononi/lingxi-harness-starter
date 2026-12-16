package com.summit.core.tool;

/**
 * How a tool call may sit in its tool batch.
 *
 * <p>Orthogonal to {@link ConcurrentPolicy}: that one decides how calls of one batch are scheduled,
 * while this one decides whether a call tolerates any company at all.</p>
 */
public enum ToolExecutionMode {
    /** The call shares its batch with whatever other calls the run admits. */
    STANDARD,
    /**
     * The call must be the sole call of its batch. A batch that also names another call — or names
     * the same tool twice — refuses this call instead of running it, because the decision the call
     * carries (ending the loop) would otherwise be taken around work requested in the same breath.
     */
    EXCLUSIVE;
}
