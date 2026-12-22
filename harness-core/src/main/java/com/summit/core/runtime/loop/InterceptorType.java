package com.summit.core.runtime.loop;

/**
 * The phase of {@link LoopInterceptor} an {@link AgenticLoopListener} method is bound to, one
 * constant per hook.
 *
 * <p>The first eight phases are loop phases: they receive a {@link LoopContext} and return an
 * {@link InterceptorResult}. {@link #BEFORE_TOOL_EXECUTION} and {@link #AFTER_TOOL_EXECUTION} are the
 * phases of one {@code ToolExecution} — a single call's executor invocation, as opposed to the
 * round's batch that {@link #BEFORE_TOOL_CALL} and {@link #AFTER_TOOL_CALL} cover.</p>
 */
public enum InterceptorType {
    BEFORE_INVOKE,
    AFTER_INVOKE,
    LOOP_START,
    LOOP_END,
    AFTER_TOOL_CALL,
    BEFORE_TOOL_CALL,
    BEFORE_COMPLETE,
    RUN_END,
    BEFORE_TOOL_EXECUTION,
    AFTER_TOOL_EXECUTION;
}
