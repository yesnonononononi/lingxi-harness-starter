package com.summit.core.model.command;

import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.model.ModelInvocationUsage;
import com.summit.core.runtime.loop.ExecutionControlSignal;

import java.util.Map;

/**
 * The control surface every model invocation shares, whatever it produces.
 *
 * <p>Retry, interruption and usage settlement are properties of an invocation, not of chat: a
 * speech or image call needs the same attempt identity, the same control signal and the same
 * settlement as a chat call. Each capability therefore carries its own command type, and this
 * interface is the part the invocation wrapper reads.</p>
 */
public interface ModelCommand<CF extends ModelConfig, R> {

    /** Execution this invocation belongs to. */
    String executionId();

    /** Identity of one attempt; a retry mints a new one and keeps the execution. */
    String responseId();

    /** Cooperative control signal, {@code null} when the invocation cannot be interrupted. */
    ExecutionControlSignal signal();

    /** Provider-side retry settings; {@code null} leaves retries to the runtime. */
    ModelRetryConfig retryConfig();

    /** Usage settlement shared by every attempt of this invocation. */
    ModelInvocationUsage invocationUsage();

    /** Runs before each attempt so the caller can count it or re-check its boundary. */
    Runnable beforeAttempt();

    /** Metadata attached to the runtime events an attempt may publish. */
    Map<String, Object> eventMetaData();

    /** Per-request dynamic HTTP headers merged on top of {@link com.summit.core.conf.ModelConfig#headersOrEmpty()} at transport time. */
    default Map<String, String> requestHeaders() {
        return Map.of();
    }

    /** Publisher for retry events; chat invocations carry one, detached media calls do not. */
    default RuntimeEventPublisher runtimeEventPublisher() {
        return null;
    }

    default boolean requireRetry() {
        return retryConfig() != null && retryConfig().isEnabled();
    }
}
