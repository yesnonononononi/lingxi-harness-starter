package com.summit.harness.springbootautoconfigure.properties;

import com.summit.core.model.ModelProtocol;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Model properties for context compaction: {@code lingxi.agent.model.conf.compact}. */
@Data
@ConfigurationProperties(prefix = "lingxi.agent.model.conf.compact")
public class CompactContextModelProperties {

    /** Wire protocol of a dedicated compaction model; absent means the chat model's protocol. */
    private ModelProtocol protocol;

    private String baseUrl;
    private String apiKey;
    private String modelName;
    private int maxTokens = 32768;
    /** Omit by default: compatible endpoints do not share a portable no-reasoning value. */
    private String reasoningEffort;
    /** Native Anthropic thinking can be disabled without an endpoint-specific effort value. */
    private String thinkingType = "disabled";
    private Integer thinkingBudgetTokens;
    private boolean returnThinking = false;
    private boolean sendThinking = false;
    /** Whether Anthropic may cache the system prompt and tool definitions across requests. */
    private boolean promptCache = true;
    /** Cache TTL for every breakpoint: {@code 5m} (default) or {@code 1h}. */
    private String promptCacheTtl;
    /** Whether Anthropic may cache the whole conversation as it grows. */
    private boolean promptCacheConversation;
    private Duration timeout = Duration.ofSeconds(60);

    /** Whether the application selected a dedicated compaction model. */
    public boolean isModelConfigured() {
        return protocol != null || hasText(baseUrl) || hasText(apiKey) || hasText(modelName);
    }

    /** Protocol a dedicated compaction model speaks; the chat model's when unstated. */
    public ModelProtocol protocolOr(ModelProtocol chatProtocol) {
        return protocol == null ? chatProtocol : protocol;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
