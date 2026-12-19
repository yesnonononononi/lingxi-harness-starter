package com.summit.core.conf;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/** Generation and editing defaults of a {@link VisionModelConfig}; a call may override each one. */
@Builder(toBuilder = true)
@Jacksonized
@JsonIgnoreProperties({"customHeaders"})
public record ImageOptions(
        String quality,
        String size,
        Integer count
) {
    public ImageOptions {
        if (count != null && count <= 0) throw new IllegalArgumentException("Image count must be positive");
    }
}
