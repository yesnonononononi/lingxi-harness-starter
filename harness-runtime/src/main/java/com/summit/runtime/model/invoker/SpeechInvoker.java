package com.summit.runtime.model.invoker;

import com.summit.core.conversation.api.ChatResponseEntity;
import com.summit.core.model.command.SpeechCommand;
import com.summit.core.model.audio.AudioModel;
import lombok.AllArgsConstructor;

/**
 * Reads one text aloud.
 *
 * <p>The command says what to read; nothing here has to dig a conversation apart to find it. The
 * retry budget, the control signal, the usage settlement and the response identity come from the
 * wrapper every other invocation uses, so this class only makes the call.</p>
 */
@AllArgsConstructor
public class SpeechInvoker extends ChatResponseInvoker<SpeechCommand> {

    private final AudioModel audioModel;

    @Override
    protected ChatResponseEntity call(SpeechCommand command) {
        return audioModel.speech(command.text(), command.audioOptions(), command.requestHeaders());
    }
}
