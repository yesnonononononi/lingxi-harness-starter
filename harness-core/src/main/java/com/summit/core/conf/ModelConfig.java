package com.summit.core.conf;

import lombok.Builder;
import lombok.Data;
import lombok.extern.jackson.Jacksonized;

import com.summit.core.conversation.message.ContentType;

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
     * Media channel this configuration drives: {@code null} for the chat channels, otherwise the
     * modality it generates.
     *
     * <p>The single fact the assembly uses to tell a modality configuration from a chat one, so
     * adding a modality adds a configuration, not another field comparison somewhere else.</p>
     */
    private ContentType channel;

    /** Reuses this request's connection and model options for synchronous context summarization. */
    private boolean reuseModelForCompaction;
    /** Independent request-level connection; absent settings retain the application's compact model. */
    private CompactModelConfig compactModel;

    /**
     * Whether the selected model accepts image input.
     *
     * <p>Nullable on purpose: every configuration written before this field existed must keep
     * working, and a boxed flag read as {@code null} is the only way to tell "unstated" from
     * "declared false". Unstated means supported, because a model that cannot see images rejects the
     * request loudly anyway.</p>
     */
    private Boolean supportsVision;

    /**
     * Effective vision capability of this selection.
     *
     * <p>The single place the null case is decided; consumers ask here instead of repeating
     * {@code Boolean.FALSE.equals(...)}.</p>
     */
    public boolean visionSupported() {
        return visionSupported(supportsVision);
    }

    /**
     * The unstated-means-supported rule itself, for the callers that carry the raw {@code Boolean}.
     *
     * <p>A runtime context receives the model's capability from the layer that resolved the
     * configuration, so it holds the same nullable flag and must decide the null case the same way.
     * Spelling the rule twice is how the two ends would drift apart the day it changes.</p>
     *
     * @param declared declared capability, {@code null} when the configuration did not say
     * @return whether image input is allowed
     */
    public static boolean visionSupported(Boolean declared) {
        return !Boolean.FALSE.equals(declared);
    }

}
