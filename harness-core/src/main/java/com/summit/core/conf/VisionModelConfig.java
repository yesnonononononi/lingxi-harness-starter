package com.summit.core.conf;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

/**
 * A selection that produces or edits images.
 *
 * <p>The options here are the model's own defaults for generation and editing; a single call may
 * override them with {@code ImageGenerationOptions}.</p>
 */
@Getter
@Setter
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
@SuperBuilder(toBuilder = true)
@Jacksonized
public class VisionModelConfig extends ModelConfig {

    private ImageOptions imageOptions;
}
