package com.summit.runtime.model.invoker;

import com.summit.core.conversation.message.TokenUsageEntity;
import com.summit.core.model.command.ModelCommand;
import com.summit.core.model.ModelInvoker;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import com.summit.runtime.util.RetryUtil;
import com.summit.runtime.model.ModelRequestFactory;
import com.summit.runtime.model.ModelRetryPolicy;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The one place an invocation gets its retries, its interruption checks and its attempt boundary.
 *
 * <p>Capabilities differ only in {@link #action(ModelCommand)}: which model they drive and what they
 * return. Everything around that — resolving the attempt, honouring the control signal, running the
 * configured retry budget — is the same for chat, speech, transcription and image generation, and
 * lives here so it cannot drift per capability.</p>
 *
 * @param <C> the capability's command type
 * @param <R> what the capability produces
 */
public abstract class AbstractInvoker<C extends ModelCommand<?,R>, R> implements ModelInvoker<C, R> {

    protected abstract R action(C command);

    /**
     * Settles one attempt's usage under the command's response identity.
     *
     * <p>Every capability reports the same way, and a detached call may carry no settlement at all.
     * That null check belongs here rather than in each {@link #action(ModelCommand)}.</p>
     */
    protected final void recordUsage(C command, TokenUsageEntity usage) {
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), usage);
        }
    }

    @Override
    public R invoke(Supplier<C> commandSupplier) throws Exception {

        C command = resolveCommand(commandSupplier);

        if (!command.requireRetry()) return invokeAttempt(command);

        AtomicBoolean firstAttempt = new AtomicBoolean(true);
        AtomicReference<C> currentAttempt = new AtomicReference<>(command);
        // Extracted so the behaviour stays explicit: the first attempt reuses the command that was
        // already resolved, later attempts resolve a brand new one from the supplier. The task is
        // a Supplier of RetryUtil.Task, so every retry hands the retry loop its own task instance.
        RetryUtil.Task<R> attempt = () -> {
            C next = firstAttempt.getAndSet(false) ? command : resolveCommand(commandSupplier);
            currentAttempt.set(next);
            return invokeAttempt(next);
        };
        RetryUtil.RetryConf<R> conf = ModelRequestFactory.buildRetryConfig(command,
                () -> attempt, currentAttempt::get);
        try {
            return RetryUtil.retry(conf);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ExecutionInterruptedException("model retry interrupted", ExecutionInterruptedException.Kind.CANCEL, error);
        }
    }

    private R invokeAttempt(C command) {
        if (command.signal() != null) command.signal().checkInterruption();
        if (Thread.currentThread().isInterrupted()) {
            throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "model invocation interrupted");
        }
        if (command.beforeAttempt() != null) command.beforeAttempt().run();
        try {
            return action(command);
        } catch (RuntimeException error) {
            Throwable cause = ModelRetryPolicy.unwrap(error);
            if (cause instanceof CancellationException || cause instanceof InterruptedException) {
                if (cause instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "model invocation cancelled");
            }
            throw error;
        }
    }

    private C resolveCommand(Supplier<C> commandSupplier) {
        Objects.requireNonNull(commandSupplier, "the supplier of the model command cannot be null");
        return Objects.requireNonNull(commandSupplier.get(), "model command cannot be null");
    }
}
