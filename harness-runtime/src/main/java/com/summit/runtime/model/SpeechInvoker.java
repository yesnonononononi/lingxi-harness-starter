package com.summit.runtime.model;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.conversation.api.ResponseMetrics;
import com.summit.core.model.SpeechCommand;
import com.summit.core.model.audio.AudioModel;
import lombok.AllArgsConstructor;

import java.util.concurrent.TimeUnit;

/**
 * Reads one text aloud.
 *
 * <p>The command says what to read; nothing here has to dig a conversation apart to find it. The
 * retry budget, the control signal and the usage settlement come from the same wrapper every other
 * invocation uses.</p>
 */
@AllArgsConstructor
public class SpeechInvoker extends AbstractInvoker<SpeechCommand, ChatResponseEntity> {

    private final AudioModel audioModel;

    @Override
    protected ChatResponseEntity action(SpeechCommand command) {
        long startNanos = System.nanoTime();
        ChatResponseEntity response = audioModel.speech(command.text(), command.audioOptions());
        response.setMetrics(ResponseMetrics.nonStreaming(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)));
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), response.getTokenUsage());
        }
        response.setResponseId(command.responseId());
        return response;
    }
}
