package com.summit.core.model;


import java.util.function.Supplier;

/**
 * One capability's invocation entry point.
 *
 * @param <C> the command carrying everything this invocation needs
 * @param <R> what the capability produces
 */
@FunctionalInterface
public interface ModelInvoker<C extends ModelCommand, R> {
    /** Reports collected usage through the command's invocationUsage before response delivery. */
    R invoke(Supplier<C> command) throws Exception;
}
