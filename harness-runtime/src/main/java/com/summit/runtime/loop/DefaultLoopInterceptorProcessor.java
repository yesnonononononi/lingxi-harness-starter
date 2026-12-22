package com.summit.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.runtime.loop.InterceptorResult;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.LoopInterceptorProcessor;
import com.summit.core.tool.ToolExecuteResult;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Drives the interceptor chain of one loop phase.
 *
 * <p>Every phase is the same walk: interceptors in ascending {@link LoopInterceptor#order()}, the
 * first result that stops delegation ends the phase and is returned, and a callback that throws is
 * either logged and skipped or propagated — as the interceptor itself declares through
 * {@link LoopInterceptor#catchErr()}. The eight hooks differ only in the callback they hand the
 * chain and in the phase name a failure is logged with.</p>
 */
@Slf4j
public class DefaultLoopInterceptorProcessor implements LoopInterceptorProcessor {
    private final LoopInterceptorFactory loopInterceptorFactory;

    public DefaultLoopInterceptorProcessor(LoopInterceptorFactory loopInterceptorFactory) {
        this.loopInterceptorFactory = Objects.requireNonNull(loopInterceptorFactory);
    }

    /** Compatibility entry point for callers supplying an initial list. */
    public DefaultLoopInterceptorProcessor(List<LoopInterceptor> interceptors) {
        Objects.requireNonNull(interceptors);
        Map<String, LoopInterceptor> initial = new LinkedHashMap<>();
        for (int index = 0; index < interceptors.size(); index++) {
            initial.put(Integer.toString(index), interceptors.get(index));
        }
        this.loopInterceptorFactory = new LoopInterceptorFactory(initial);
    }

    @Override
    public InterceptorResult onLoopStart(LoopContext context) {
        return dispatch("on loop start", interceptor -> interceptor.onLoopStart(context));
    }

    @Override
    public InterceptorResult onBeforeModelInvoke(LoopContext context) {
        return dispatch("before the invocation of model", interceptor -> interceptor.onBeforeModelInvoke(context));
    }

    @Override
    public InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
        return dispatch("after the model invoke", interceptor -> interceptor.onAfterModelInvoke(context, response));
    }

    @Override
    public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
        return dispatch("after the tool call", interceptor -> interceptor.onAfterToolCall(context, results));
    }

    @Override
    public InterceptorResult onBeforeToolCall(LoopContext context) {
        return dispatch("before the tool call", interceptor -> interceptor.onBeforeToolCall(context));
    }

    @Override
    public InterceptorResult onBeforeComplete(LoopContext context) {
        return dispatch("before completion", interceptor -> interceptor.onBeforeComplete(context));
    }

    @Override
    public InterceptorResult onLoopEnd(LoopContext context) {
        return dispatch("on loop end", interceptor -> interceptor.onLoopEnd(context));
    }

    @Override
    public InterceptorResult onRunEnd(Execution execution) {
        return dispatch("on run end", interceptor -> interceptor.onRunEnd(execution));
    }

    /**
     * Walks the chain for one phase.
     *
     * @param stage what the phase is called in the failure log, for example {@code before the tool call}
     * @param call  the callback of that phase
     * @return the first result that stops delegation, or {@link #NONE} when the whole chain ran through
     */
    private InterceptorResult dispatch(String stage, Function<LoopInterceptor, InterceptorResult> call) {
        for (LoopInterceptor interceptor : loopInterceptorFactory.getInterceptors()) {
            try {
                InterceptorResult result = call.apply(interceptor);
                if (result.next()) {
                    continue;
                }
                return result;
            } catch (Exception e) {
                if (!interceptor.catchErr()) {
                    throw e;
                }
                log.error("Error occurred while processing loop interceptor {} interceptor={}, order={}",
                        stage, interceptor.getClass().getName(), interceptor.order(), e);
            }
        }
        return NONE;
    }
}
