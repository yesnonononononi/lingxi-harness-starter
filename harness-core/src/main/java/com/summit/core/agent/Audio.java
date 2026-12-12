package com.summit.core.agent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;
import lombok.NonNull;

import java.net.URI;
import java.util.Objects;

/**
 * Speech produced by an audio model, either inline as base64 or as a provider URL.
 *
 * <p>Deliberately not folded into {@link Image}: {@code detailLevel} and {@code revisedPrompt} mean
 * nothing for speech, and one shared class would leak each modality's fields into every consumer of
 * the other. Both travel together in {@link GeneratedAttachments}.</p>
 */
@Data
@Builder
public class Audio {

    public static final String DEFAULT_MIME_TYPE = "audio/mpeg";

    /**
     * Hard ceiling of one inline audio payload, counted in base64 characters.
     *
     * <p>The same judgement {@code Image.MAX_INLINE_BASE64_LENGTH} makes: a payload above it is
     * refused instead of being carried through checkpoints, because decoding it just to reject it
     * would pay the cost twice.</p>
     */
    public static final long MAX_INLINE_BASE64_LENGTH = 20L * 1024 * 1024;

    private final URI url;
    private final String base64Data;
    private final String mimeType;

    @JsonCreator
    private Audio(@JsonProperty("url") URI url,
                  @JsonProperty("base64Data") String base64Data,
                  @JsonProperty("mimeType") String mimeType) {
        this.url = url;
        this.base64Data = base64Data;
        this.mimeType = mimeType;
    }

    public static Audio from(@NonNull URI url) {
        return new Audio(url, null, DEFAULT_MIME_TYPE);
    }

    public static Audio from(String base64Data) {
        return from(base64Data, DEFAULT_MIME_TYPE);
    }

    public static Audio from(String base64Data, String mimeType) {
        if (base64Data == null || base64Data.isEmpty()) throw new IllegalArgumentException("base64Data cannot be null");
        if (mimeType == null || mimeType.isEmpty()) throw new IllegalArgumentException("mimeType cannot be null");
        return new Audio(null, base64Data, mimeType);
    }

    public @NonNull String mimeType() {
        return Objects.requireNonNullElse(this.mimeType, DEFAULT_MIME_TYPE);
    }
}
