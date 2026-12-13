package com.summit.runtime.model.invoker;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.model.command.ModelCommand;

import java.util.concurrent.TimeUnit;

/**
 * The one place a non-streaming invocation settles a chat-shaped response.
 *
 * <p>Chat, image generation and speech synthesis differ only in the call they make: all three answer
 * with a {@link ChatResponseEntity}, and all three owe that response the same duration, the same usage
 * settlement and the same response identity. Those three steps live here so a capability cannot
 * forget one of them, and so adding a capability does not mean copying them again.</p>
 *
 * @param <C> the capability's command type
 */
public abstract class ChatResponseInvoker<C extends ModelCommand<?, ChatResponseEntity>> extends AbstractInvoker<C , ChatResponseEntity> {

    @Override
    protected final ChatResponseEntity action(C command) {
        long startNanos = System.nanoTime();
        ChatResponseEntity response = call(command);
        // A streaming attempt measured its own time to first token while the deltas arrived; measuring
        // it again from here would overwrite the only real TTFT with a whole-call duration.
        if (response.getMetrics() == null) {
            response.setMetrics(ResponseMetrics.nonStreaming(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)));
        }
        recordUsage(command, response.getTokenUsage());
        response.setResponseId(command.responseId());
        return response;
    }

    /** Performs the single provider call; duration, usage and identity stay with the wrapper. */
    protected abstract ChatResponseEntity call(C command);
}
