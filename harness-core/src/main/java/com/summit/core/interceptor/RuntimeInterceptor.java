package com.summit.core.interceptor;

public interface RuntimeInterceptor<T> {

    /**
     * Runs before the intercepted call; see {@link #order()} for where this hook sits in the chain.
     *
     * @param invocationContext invocation context
     */
    void pre(InvocationContext<T> invocationContext) ;

    /** Runs after the intercepted call, in the reverse of the {@link #order()} chain. */
    void after(InvocationContext<T> invocationContext,Object result);

    /**
     * Position of this interceptor in the chain, sorted ascending once and then used by both hooks:
     * {@code pre} runs in that order, {@code after} runs in reverse. A smaller number is therefore
     * closer to the outside of the call — first to see it, last to see its result; a larger number
     * is closer to the call itself. There is no reserved range: {@code 0} is the default, negative
     * values run earlier, and any {@code int} is legal, {@link Integer#MIN_VALUE} included.
     *
     * @return interceptor order
     */
    default Integer order() {
        return 0;
    }

    default void onError(Throwable throwable,InvocationContext<T> invocationContext) throws Throwable  {
        throw throwable;
    }
}
