package com.summit.runtime.model;

import com.summit.core.model.TranscriptionCommand;
import com.summit.core.model.audio.AudioModel;
import com.summit.core.model.audio.Transcription;
import lombok.AllArgsConstructor;

/**
 * Turns one recording into text.
 *
 * <p>Returns the transcription itself rather than a chat response: a transcription is a conversion,
 * not a round of the agent loop, so it carries no response identity or attachments. The wrapper
 * still supplies retries, interruption and usage settlement.</p>
 */
@AllArgsConstructor
public class TranscriptionInvoker extends AbstractInvoker<TranscriptionCommand, Transcription> {

    private final AudioModel audioModel;

    @Override
    protected Transcription action(TranscriptionCommand command) {
        Transcription transcription = audioModel.transcribe(command.audio(), command.options());
        if (command.invocationUsage() != null) {
            command.invocationUsage().recordUsage(command.responseId(), transcription.usage());
        }
        return transcription;
    }
}
