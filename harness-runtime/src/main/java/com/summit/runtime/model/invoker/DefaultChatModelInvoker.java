package com.summit.runtime.model.invoker;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.ModelChatCommand;
import com.summit.core.model.chat.ChatModel;
import com.summit.core.model.streaming.StreamingModelResponseHandler;
import com.summit.core.runtime.loop.suspension.ExecutionInterruptedException;
import lombok.AllArgsConstructor;

import java.util.concurrent.*;

@AllArgsConstructor
public class DefaultChatModelInvoker extends ChatResponseInvoker<ModelChatCommand> {
    private ChatModel chatModel;

    @Override
    protected ChatResponseEntity call(ModelChatCommand chatCommand) {
        if(chatCommand.streaming()) {
            return this.invokeWithStreaming(chatCommand);
        }else{
            return chatModel.chat(chatCommand.chatRequest());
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
}
