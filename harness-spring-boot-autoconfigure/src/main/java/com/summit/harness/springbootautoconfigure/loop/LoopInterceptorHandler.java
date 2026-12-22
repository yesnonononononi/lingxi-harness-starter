package com.summit.harness.springbootautoconfigure.loop;

import com.summit.core.runtime.loop.AgenticLoopListener;
import com.summit.core.runtime.loop.InterceptorResult;
import com.summit.core.runtime.loop.InterceptorType;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.runtime.loop.LoopInterceptorFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.*;

/**
 * Registers every {@link AgenticLoopListener} method found on a Spring bean as a
 * {@code LoopInterceptor} of the phase the annotation names.
 */
@Component
@RequiredArgsConstructor
public class LoopInterceptorHandler implements ApplicationRunner {
    private final ApplicationContext applicationContext;
    private final LoopInterceptorFactory loopInterceptorFactory;

    @Override
    public void run(ApplicationArguments args) {
        String[] beanDefinitionNames = applicationContext.getBeanDefinitionNames();
        for (String beanDefinitionName : beanDefinitionNames) {

            Class<?> beanType = applicationContext.getType(beanDefinitionName);

            if (beanType == null ) continue;


            Class<?> userClass = ClassUtils.getUserClass(beanType);

            List<Method> hits = new ArrayList<>(Arrays.stream(ReflectionUtils.getAllDeclaredMethods(userClass))
                    .filter(m -> m.isAnnotationPresent(AgenticLoopListener.class))
                    .toList());

            for (Class<?> itf : ClassUtils.getAllInterfacesForClassAsSet(userClass)) {
                for (Method m : itf.getDeclaredMethods()) {
                    if (m.isAnnotationPresent(AgenticLoopListener.class)) hits.add(m);
                }
            }

            if ((hits = resolveHits(hits)).isEmpty()) continue;

            Object bean = applicationContext.getBean(beanDefinitionName);

            for (Method method : hits) {
                AgenticLoopListener listener = method.getAnnotation(AgenticLoopListener.class);

                Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());

                register(listener, invocable, bean);
            }
        }
    }

    /**
     * Binds one annotated method to the hook of its phase, after checking the signature that phase
     * is called with.
     */
    private void register(AgenticLoopListener listener, Method invocable, Object bean) {
        String identity = identity(listener);
        switch (listener.value()) {
            case BEFORE_TOOL_EXECUTION -> {
                requireParameters(invocable, identity, ToolExecution.class);
                requireReturn(invocable, identity, ToolExecuteResult.class);
                loopInterceptorFactory.registerBeforeToolExecution(listener,
                        call -> (ToolExecuteResult) ReflectionUtils.invokeMethod(invocable, bean, call));
            }
            case AFTER_TOOL_EXECUTION -> {
                requireParameters(invocable, identity, ToolExecution.class, ToolExecuteResult.class);
                requireReturn(invocable, identity, void.class);
                loopInterceptorFactory.registerAfterToolExecution(listener,
                        (call, result) -> ReflectionUtils.invokeMethod(invocable, bean, call, result));
            }
            default -> {
                requireParameters(invocable, identity, LoopContext.class);
                requireReturn(invocable, identity, InterceptorResult.class);
                loopInterceptorFactory.register(listener,
                        context -> (InterceptorResult) ReflectionUtils.invokeMethod(invocable, bean, context));
            }
        }
    }

    private static String identity(AgenticLoopListener listener) {
        return (listener.name() == null || listener.name().isEmpty())
                ? listener.order() + "" : listener.name();
    }

    private static void requireParameters(Method invocable, String identity, Class<?>... types) {
        Class<?>[] parameterTypes = invocable.getParameterTypes();
        if (parameterTypes.length != types.length) {
            throw new IllegalStateException("Target method must take " + types.length + " param(s) " + identity);
        }
        for (int index = 0; index < types.length; index++) {
            if (!parameterTypes[index].isAssignableFrom(types[index])) {
                throw new IllegalStateException("Target method param " + index + " must be "
                        + types[index].getSimpleName() + " " + identity);
            }
        }
    }

    private static void requireReturn(Method invocable, String identity, Class<?> expected) {
        if (!expected.isAssignableFrom(invocable.getReturnType())) {
            throw new IllegalStateException("Target method return must be " + expected.getSimpleName()
                    + ": " + identity);
        }
    }

    private List<Method> resolveHits(List<Method> hits){
        Map<String, Method> unique = new LinkedHashMap<>();
        for (Method m : hits) {
            String key = m.getName() + Arrays.toString(m.getParameterTypes());
            unique.merge(key, m, (a, b) ->
                    a.getDeclaringClass().isAssignableFrom(b.getDeclaringClass()) ? b : a);
        }
        return new ArrayList<>(unique.values());
    }
}
