package com.summit.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.summit.core.model.audio.AudioGenerationOptions;
import com.summit.core.model.image.ImageGenerationOptions;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Per-call specifications of every media modality, one component each.
 *
 * <p>Requests and the agent request carry this single value: the invoker that owns a modality reads
 * its own component, and nothing on the request path branches on "which modality is this". A new
 * modality adds one component here instead of one field on every carrying type.</p>
 */
@Builder(toBuilder = true)
@Jacksonized
public record ModalityOptions(ImageGenerationOptions image, AudioGenerationOptions audio) {

    public static final ModalityOptions EMPTY = new ModalityOptions(null, null);

    /** Whether the caller stated no specification for any modality. */
    @JsonIgnore
    public boolean isEmpty() {
        return image == null && audio == null;
    }
}
