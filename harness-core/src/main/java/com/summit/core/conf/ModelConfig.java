package com.summit.core.conf;

import lombok.Builder;
import lombok.Data;
import lombok.extern.jackson.Jacksonized;

import java.time.Duration;
import java.util.Map;

/**
 * One model selection: which provider, which endpoint, which model name.
 *
 * <p>Endpoint fields are optional so a deployment can keep credentials out of its configuration files
 * and let each request carry its own {@code ModelConfig}. Anything that actually builds a model has to
 * tolerate them being absent; the provider name still has to resolve to a registered provider.</p>
 */
@Data
@Builder(toBuilder = true)
@Jacksonized
public class ModelConfig {
    @Builder(toBuilder = true)
    @Jacksonized
    public record AnthropicOptions(
            /*
              Optional Anthropic thinking mode; inferred from the model name and effort when absent.
              */
            String thinkingType,
            /* Optional token budget for Anthropic manual thinking. */
            Integer thinkingBudgetTokens,
            /*
              Whether Anthropic may cache the system prompt and tool definitions across requests.

              <p>Anthropic reuses a prompt prefix only when the request marks it with {@code cache_control};
              without that marker {@code cache_read_input_tokens} stays zero however often the prefix repeats.
              A cache write costs 1.25x and a read 0.1x, so the marker pays off from the second request that
              shares the prefix.</p>
             */
            boolean promptCache,
            /*
              How long Anthropic keeps a cached prefix: {@code 5m} (default) or {@code 1h}. Applies to every
              breakpoint; a cache hit refreshes it, so {@code 1h} is only worth its higher write price when
              requests sharing the prefix are more than five minutes apart.
             */
            String promptCacheTtl,
            /*
              Whether Anthropic may cache the whole conversation and move the breakpoint forward as it grows.

              <p>An agent loop re-sends an ever longer prefix, so this reads the earlier rounds back from the
              cache instead of reprocessing them. It only pays off while the head of the conversation stays
              byte-identical: a request whose beginning changes every round pays the write price and reads
              nothing, which costs more than no caching at all.</p>
             */
            boolean promptCacheConversation
    ) {
    }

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

    @Builder(toBuilder = true)
    @Jacksonized
    public record CompactModelConfig(String baseUrl, String apiKey, String modelName) {
    }

    private String baseUrl;
    private String apiKey;
    private String modelName;
    private String provider;
    private Duration timeout;
    private Integer maxTokens;
    @Builder.Default
    private boolean stream = false;
    private String reasoningEffort;
    private boolean returnThinking;
    private boolean sendThinking;
    @Builder.Default
    private int maxRetries = 3;
    private AnthropicOptions anthropicOptions;
    private ImageOptions imageOptions;

    /**
     * Largest PDF document this request may carry inline, in bytes of the decoded file.
     *
     * <p>PDF is sent as a document rather than flattened into text, so the provider reads the whole
     * file and its cost grows with the page count: a single scanned report can dominate a request.
     * The budget belongs to the request, next to {@code maxTokens} and {@code timeout}, because that
     * is the scope a caller actually tunes. An oversized document fails the request instead of being
     * truncated, so nobody mistakes a shortened document for a complete answer.</p>
     */
    @Builder.Default
    private long maxPdfBytes = DEFAULT_MAX_PDF_BYTES;

    /** 10 MiB: a large text PDF, well below the 32 MiB per-request body guard of either provider. */
    public static final long DEFAULT_MAX_PDF_BYTES = 10L * 1024 * 1024;

    /** Reuses this request's connection and model options for synchronous context summarization. */
    private boolean reuseModelForCompaction;
    /** Independent request-level connection; absent settings retain the application's compact model. */
    private CompactModelConfig compactModel;

}
