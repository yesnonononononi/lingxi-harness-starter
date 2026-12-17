package com.summit.runtime.model.invoker;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingModelResponseHandler;
import com.summit.core.runtime.loop.ExecutionControlSignal;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import lombok.AllArgsConstructor;

import java.util.concurrent.*;

@AllArgsConstructor
public class DefaultChatModelInvoker extends ChatResponseInvoker<ModelChatCommand> {

    /** How long an attempt waits for its response before looking at the control signal again. */
    private static final long CONTROL_POLL_MILLIS = 100;

    /**
     * Owns the blocking provider call of a plain (non-streaming) attempt.
     *
     * <p>The plain endpoint answers on the calling thread, so a stop request has nothing to
     * interrupt until the whole body has arrived. Handing the call to a virtual thread keeps the
     * invoking thread free to poll the control signal, and interrupting that worker aborts the
     * pending HTTP exchange.</p>
     */
    private static final ExecutorService BLOCKING_CALLS = Executors.newVirtualThreadPerTaskExecutor();

    private ChatModel chatModel;

    @Override
    protected ChatResponseEntity call(ModelChatCommand chatCommand) {
        if(chatCommand.streaming()) {
            return this.invokeWithStreaming(chatCommand);
        }else{
            return this.invokeWithoutStreaming(chatCommand);
        }
    }


    private ChatResponseEntity invokeWithStreaming(ModelChatCommand chatCommand){

        StreamingModelResponseHandler handler = chatCommand.streamingChatResponseHandler();
        if (handler == null) {
            throw new IllegalStateException("streamingChatResponseHandler must not be null for a streaming invocation");
        }
        try {
            handler.markInvocationStart();
            this.chatModel.chat(chatCommand.chatRequest(), handler);
        } catch (RuntimeException | Error error) {
            handler.onError(error);
            throw error;
        }

        CompletableFuture<ChatResponseEntity> future = handler.completion();

        while (true) {
            handler.interruptIfRequested();
            try {
                ChatResponseEntity response = future.get(100, TimeUnit.MILLISECONDS);
                response.setResponseId(chatCommand.responseId());
                return response;
            } catch (TimeoutException ignored) {
                // Observe control even while the provider emits no deltas.
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                handler.interruptIfRequested();
                throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "model invocation interrupted");
            } catch (CancellationException error) {
                handler.interrupt(ExecutionInterruptedException.Kind.CANCEL);
                throw error;
            } catch (ExecutionException error) {
                throw new CompletionException(error.getCause());
            }
        }
    }

    /**
     * Drives one plain (non-streaming) completion.
     *
     * <p>Same checkpoint contract as {@link #invokeWithStreaming}: while no response has arrived, the
     * invoking thread reads the control signal every {@value #CONTROL_POLL_MILLIS} ms. A stop request
     * interrupts the worker, aborting the pending exchange instead of letting the response arrive
     * first and only then discovering that the round was cancelled.</p>
     */
    private ChatResponseEntity invokeWithoutStreaming(ModelChatCommand chatCommand) {
        Future<ChatResponseEntity> future = BLOCKING_CALLS.submit(() -> this.chatModel.chat(chatCommand.chatRequest()));
        while (true) {
            try {
                return future.get(CONTROL_POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // Observe control even while the provider has not emitted the response.
                interruptWorkerIfRequested(chatCommand, future);
            } catch (InterruptedException error) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new ExecutionInterruptedException(ExecutionInterruptedException.Kind.CANCEL, "model invocation interrupted");
            } catch (ExecutionException error) {
                // The provider's own failure keeps its identity: callers discriminate on its type.
                Throwable failure = error.getCause();
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error fatal) throw fatal;
                throw new CompletionException(failure);
            }
        }
    }

    /**
     * Aborts the pending exchange when the attempt must stop before the provider answered.
     *
     * @throws ExecutionInterruptedException the kind the control signal asks for
     */
    private static void interruptWorkerIfRequested(ModelChatCommand chatCommand, Future<?> future) {
        ExecutionControlSignal signal = chatCommand.signal();
        if (signal == null || !(signal.isCancelRequired() || signal.isSuspendRequired())) {
            return;
        }
        future.cancel(true);
        signal.checkInterruption();
    }
}
