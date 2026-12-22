package com.summit.runtime.tool;

import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;

import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Stubs for the per-call tool phases. A lambda cannot express one — {@code order()} is the only
 * abstract method of {@link LoopInterceptor} — so the hooks a test needs are spelled out here.
 */
public final class ToolPhaseStubs {

    private ToolPhaseStubs() {
    }

    /**
     * An interceptor that answers {@code onBeforeToolExecution}: a non-null result refuses the call.
     */
    public static LoopInterceptor before(int order, Function<ToolExecution, ToolExecuteResult> answer) {
        return new LoopInterceptor() {
            @Override
            public int order() {
                return order;
            }

            @Override
            public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
                return answer.apply(call);
            }
        };
    }

    /** An interceptor that answers {@code onAfterToolExecution}. */
    public static LoopInterceptor after(int order, BiConsumer<ToolExecution, ToolExecuteResult> answer) {
        return new LoopInterceptor() {
            @Override
            public int order() {
                return order;
            }

            @Override
            public void onAfterToolExecution(ToolExecution call, ToolExecuteResult result) {
                answer.accept(call, result);
            }
        };
    }
}
