package com.summit.core.conf;

import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.audio.TranscriptionOptions;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

/**
 * A selection that hears and speaks: text-to-speech and speech-to-text.
 *
 * <p>One selection serves both directions because they share an endpoint family and a credential; the
 * two option blocks stay separate because a voice and a transcription language have nothing in
 * common. Either block may be absent, in which case the provider's own default applies.</p>
 */
@Getter
@Setter
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
@SuperBuilder(toBuilder = true)
@Jacksonized
public class AudioModelConfig extends ModelConfig {

    /** Defaults for reading text aloud (text-to-speech). */
    private AudioGenerationOptions tts;
    /** Defaults for turning speech into text (speech-to-text). */
    private TranscriptionOptions stt;
}
