package com.summit.core.model.audio;

import com.summit.core.conversation.message.TokenUsageEntity;

/**
 * Result of one transcription call: the text, whatever duration the provider reported, and its usage.
 *
 * <p>Not a {@code ChatResponseEntity}: a transcription is a business-side conversion, not a round of
 * the agent loop, so it carries no response identity, no attachments and no finish reason.</p>
 */
public record Transcription(String text, Double durationSeconds, TokenUsageEntity usage) {

    public Transcription {
        text = text == null ? "" : text;
    }
}
