package com.summit.core.model;


import com.summit.core.model.command.ModelCommand;

import java.util.function.Supplier;

/**
 * One capability's invocation entry point.
 *
 * @param <CMD> the command carrying everything this invocation needs
 * @param <R> what the capability produces
 */

public interface ModelInvoker<CMD extends ModelCommand<?,R>, R> {
    /** Reports collected usage through the command's invocationUsage before response delivery. */
    R invoke(Supplier<CMD> command) throws Exception;

}
