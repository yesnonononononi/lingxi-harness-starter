package com.summit.core.utils;

/**
 * Unwrapping the wrapper exceptions transports and sessions add.
 */
public final class ThrowableUtil {

    private ThrowableUtil() {
    }

    /**
     * Follows the cause chain to its end, so the transport- or OS-level reason is reached when the
     * outer exception only says which layer gave up.
     *
     * @param failure the exception that was thrown
     * @return the last cause in the chain, or {@code failure} itself when it has none
     */
    public static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}
