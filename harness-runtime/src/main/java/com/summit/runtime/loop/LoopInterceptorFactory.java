package com.summit.runtime.loop;

import com.summit.core.runtime.loop.AgenticLoopListener;
import com.summit.core.runtime.loop.InterceptorType;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.runtime.loop.InterceptorResult;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.LoopMessages;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j

public class LoopInterceptorFactory {
    private final ConcurrentHashMap<String, LoopInterceptor> interceptors = new ConcurrentHashMap<>();

    public LoopInterceptorFactory(Map<String, LoopInterceptor> beans) {
        beans.forEach((beanName, interceptor) ->
                interceptors.put(orDefault(beanName, interceptor.order()), interceptor));
    }

    /**
     * Registers a method annotated for one of the loop phases, which wrap a
     * {@link Function#apply(Object)} as one {@link LoopInterceptor}.
     */
    public LoopInterceptor register(AgenticLoopListener agenticLoopListener, Function<LoopContext, InterceptorResult> method) {
        Objects.requireNonNull(method,"The target method cannot be null");
        InterceptorType selected = agenticLoopListener.value();
        if (selected == InterceptorType.BEFORE_TOOL_EXECUTION || selected == InterceptorType.AFTER_TOOL_EXECUTION) {
            throw new IllegalArgumentException("A per-call tool phase is registered through its own entry point: " + selected);
        }

        LoopInterceptor loopInterceptor = new LoopInterceptor() {
            @Override
            public InterceptorResult onBeforeModelInvoke(LoopContext context) {
                return when(InterceptorType.BEFORE_INVOKE, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onAfterModelInvoke(LoopContext context, ChatResponseEntity response) {
                return when(InterceptorType.AFTER_INVOKE, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onAfterToolCall(LoopContext context, List<ToolExecuteResult> results) {
                return when(InterceptorType.AFTER_TOOL_CALL, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onBeforeToolCall(LoopContext context) {
                return when(InterceptorType.BEFORE_TOOL_CALL, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onBeforeComplete(LoopContext context) {
                return when(InterceptorType.BEFORE_COMPLETE, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onLoopEnd(LoopContext context) {
                return when(InterceptorType.LOOP_END, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onLoopStart(LoopContext context) {
                return when(InterceptorType.LOOP_START, selected, () -> method.apply(context));
            }

            @Override
            public InterceptorResult onRunEnd(Execution execution) {
                return when(InterceptorType.RUN_END, selected, () -> method.apply(
                        LoopContext.builder()
                                .loopMessages(LoopMessages.builder().execution(execution).build())
                                .build()
                ));
            }

            @Override
            public int order() {
                return agenticLoopListener.order();
            }

            @Override
            public boolean catchErr() {
                return agenticLoopListener.catchErr();
            }
        };

        this.register(agenticLoopListener.name(),loopInterceptor);
        return loopInterceptor;
    }

    /** Registers a method annotated {@link InterceptorType#BEFORE_TOOL_EXECUTION}. */
    public LoopInterceptor registerBeforeToolExecution(AgenticLoopListener agenticLoopListener,
                                                     Function<ToolExecution, ToolExecuteResult> method) {
        Objects.requireNonNull(method, "The target method cannot be null");
        LoopInterceptor loopInterceptor = new LoopInterceptor() {
            @Override
            public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
                return method.apply(call);
            }

            @Override
            public int order() {
                return agenticLoopListener.order();
            }

            @Override
            public boolean catchErr() {
                return agenticLoopListener.catchErr();
            }
        };
        this.register(agenticLoopListener.name(), loopInterceptor);
        return loopInterceptor;
    }

    /** Registers a method annotated {@link InterceptorType#AFTER_TOOL_EXECUTION}. */
    public LoopInterceptor registerAfterToolExecution(AgenticLoopListener agenticLoopListener,
                                                    BiConsumer<ToolExecution, ToolExecuteResult> method) {
        Objects.requireNonNull(method, "The target method cannot be null");
        LoopInterceptor loopInterceptor = new LoopInterceptor() {
            @Override
            public void onAfterToolExecution(ToolExecution call, ToolExecuteResult result) {
                method.accept(call, result);
            }

            @Override
            public int order() {
                return agenticLoopListener.order();
            }

            @Override
            public boolean catchErr() {
                return agenticLoopListener.catchErr();
            }
        };
        this.register(agenticLoopListener.name(), loopInterceptor);
        return loopInterceptor;
    }

    public void register(String name, LoopInterceptor loopInterceptor) {
        String key = orDefault(name, loopInterceptor.order());
        if (interceptors.putIfAbsent(key, loopInterceptor) != null) {
            throw new IllegalStateException("Duplicated name " + key);
        }
    }

    public void register(LoopInterceptor loopInterceptor){
        register(null,loopInterceptor);
    }

    public LoopInterceptor unRegister(String name, Integer order) {
        Map<String, LoopInterceptor> result = extractResultList(name, order);

        if (result != null && !result.isEmpty()) {
            if (result.size() > 1) {
                throw new RuntimeException("Found lots of elements which meets your condition" + result);
            }
        } else {
            return null;
        }

        result.forEach(this.interceptors::remove);

        return  new ArrayList<>(result.values()).getFirst();
    }

    private @Nullable Map<String, LoopInterceptor> extractResultList(String name, Integer order) {
        Map<String,LoopInterceptor> result = null;

        for (Map.Entry<String, LoopInterceptor> interceptorEntry : this.interceptors.entrySet()) {
            String interceptorName = interceptorEntry.getKey();
            LoopInterceptor loopInterceptor = interceptorEntry.getValue();

            if ((name != null && !name.isEmpty() && name.equals(interceptorName)) || (order != null && loopInterceptor.order() == order)) {
                result = Objects.requireNonNullElse(result,new HashMap<>());
                result.put(interceptorName,loopInterceptor);
            }
        }
        return result;
    }

    public Map<String, LoopInterceptor> get() {
        return interceptors.entrySet().stream()
                .sorted(Comparator.comparingInt(e -> e.getValue().order()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (a, b) -> a, LinkedHashMap::new));
    }

    public List<LoopInterceptor> getInterceptors() {
       return this.interceptors.values().stream()
                .sorted(Comparator.comparingInt(LoopInterceptor::order))
                .toList();
    }

    private String orDefault(String name, int order){
        if(name != null && !name.isEmpty())return name;
        return "LoopInterceptor-"+UUID.randomUUID()+"-"+order;
    }

    /** The annotated method answers only for its own phase; every other hook stays a no-op. */
    private static InterceptorResult when(InterceptorType phase, InterceptorType selected,
                                          Supplier<InterceptorResult> call) {
        return selected == phase ? call.get() : InterceptorResult.NONE;
    }

}
