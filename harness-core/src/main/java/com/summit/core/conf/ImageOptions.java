package com.summit.core.conf;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

import java.util.Map;

/** Generation and editing defaults of a {@link VisionModelConfig}; a call may override each one. */
@Builder(toBuilder = true)
@Jacksonized
public record ImageOptions(
        String quality,
        String size,
        Map<String, String> customHeaders,
        Integer count
) {
    /** Compatibility constructor for existing model configurations. */
    public ImageOptions(String quality, String size, Map<String, String> customHeaders) {
        this(quality, size, customHeaders, null);
    }

    public ImageOptions {
        if (count != null && count <= 0) throw new IllegalArgumentException("Image count must be positive");
        customHeaders = customHeaders == null ? Map.of() : Map.copyOf(customHeaders);
    }
}
