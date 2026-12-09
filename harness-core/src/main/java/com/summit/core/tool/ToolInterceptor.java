package com.summit.core.tool;

import com.summit.core.interceptor.RuntimeInterceptor;

/**
 * Wraps one executor invocation: {@code pre} runs once the call was admitted and before the
 * executor is entered, {@code after} runs on the result it returned.
 *
 * <p>An interceptor cannot refuse a call. Both hooks return nothing, so a refusal raised by throwing
 * is reported as a failed execution rather than a rejected call, still enters this chain and the
 * tool's timeout, and is invisible to callers that read only the result's status. Refusal belongs to
 * {@link ToolExecutionPolicy}, which returns a result and runs before any interceptor — see
 * {@code DefaultToolExecutionManager} for the exact order.</p>
 */
public interface ToolInterceptor extends RuntimeInterceptor<ToolExecution> {

    /**
     * Order of an interceptor whose {@code after} must observe the result every other interceptor has
     * finished with. {@code pre} therefore runs against the untouched argument context first, which
     * is harmless for an interceptor that only transforms output.
     */
    int OUTERMOST = Integer.MIN_VALUE;
}
