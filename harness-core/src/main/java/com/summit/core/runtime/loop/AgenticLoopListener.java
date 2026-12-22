package com.summit.core.runtime.loop;


import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Registers a loop callback on a method visible from the type exposed by Spring,
 * as returned by {@code ApplicationContext.getType(beanName)}.
 * If an {@code @Bean} method exposes an interface type, annotate the interface method;
 * the implementation's {@code @Override} method will be invoked correctly.
 *
 * <p>The signature the annotated method must declare follows the phase it names:</p>
 * <ul>
 *   <li>every phase except {@link InterceptorType#BEFORE_TOOL_EXECUTION} and
 *       {@link InterceptorType#AFTER_TOOL_EXECUTION} takes one {@code LoopContext} and returns an
 *       {@code InterceptorResult};</li>
 *   <li>{@link InterceptorType#BEFORE_TOOL_EXECUTION} takes one {@code ToolExecution} and returns a
 *       {@code ToolExecuteResult} — {@code null} admits the call, a result refuses it;</li>
 *   <li>{@link InterceptorType#AFTER_TOOL_EXECUTION} takes {@code ToolExecution} and
 *       {@code ToolExecuteResult} and returns {@code void}.</li>
 * </ul>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AgenticLoopListener {
    InterceptorType value();
    String name();
    int order();
    boolean catchErr() default false;
}
