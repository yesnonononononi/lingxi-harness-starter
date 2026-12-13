package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.model.ModelChatCommand;
import com.summit.core.model.ModelProviderRegistry;
import com.summit.core.model.chat.ChatModel;
import com.summit.runtime.model.DefaultChatModelInvoker;

import java.time.Duration;
import java.util.Objects;

/**
 * Resolves the compaction model of one request from that request's own configuration reference.
 *
 * <p>There is no application-level fallback: a run that compacts carries a
 * {@code modelConfigSpec}, the same one its chat calls use, and the summary runs on the connection
 * that reference resolves to. A request without one cannot compact and says so, instead of quietly
 * borrowing a model from a properties file the caller never mentioned.</p>
 *
 * <p>Call semantics come from {@link ModelBehavior#COMPACT}: a summary must not inherit the chat
 * request's effort or thinking flags, or it spends its own output budget reasoning.</p>
 */
public final class RequestCompactModelResolver {
    private final SensitiveDataProvider<ModelConfig> configurations;
    private final ModelProviderRegistry<ChatModel> providers;

    public RequestCompactModelResolver(SensitiveDataProvider<ModelConfig> configurations,
                                       ModelProviderRegistry<ChatModel> providers) {
        this.configurations = configurations;
        this.providers = providers;
    }

    public ChatModel resolve(AgentRequest request) {
        Objects.requireNonNull(request, "Agent request is required for context compaction");

        SensitiveDataSpec spec = request.getModelConfigSpec();
        if (spec == null) {
            throw new IllegalStateException(
                    "Context compaction requires a request model configuration reference: modelConfigSpec is required");
        }
        if (configurations == null) {
            throw new IllegalStateException("A model configuration reference requires a SensitiveDataProvider<ModelConfig>");
        }
        ModelConfig config = configurations.get(spec.getId(), spec.getVersion());
        if (config == null) {
            throw new IllegalStateException("Model configuration revision is unavailable: id="
                    + spec.getId() + ", version=" + spec.getVersion());
        }

        ModelConfig selected;
        if (config.isReuseModelForCompaction()) {
            // Connection from the request revision, call semantics from the summary profile.
            selected = ModelBehavior.COMPACT.applyTo(config);
        } else if (config.getCompactModel() != null) {
            ModelConfig.CompactModelConfig compact = config.getCompactModel();

            if (compact.baseUrl() == null || compact.baseUrl().isBlank()
                    || compact.apiKey() == null || compact.apiKey().isBlank()
                    || compact.modelName() == null || compact.modelName().isBlank()) {
                throw new IllegalArgumentException("Compact model baseUrl, apiKey and modelName must all be non-blank");
            }

            // The compact call speaks the same protocol as the request it serves: a dotted suffix in a
            // model name says nothing about the wire format.
            selected = ModelBehavior.COMPACT.applyTo(ModelConfig.builder()
                    .baseUrl(compact.baseUrl())
                    .apiKey(compact.apiKey())
                    .modelName(compact.modelName())
                    .protocol(config.getProtocol())
                    .timeout(config.getTimeout())
                    .maxRetries(config.getMaxRetries())
                    .build());

        } else {
            throw new IllegalStateException(
                    "Compaction requires either reuseModelForCompaction or a dedicated compact model configuration");
        }
        return createCompactModel(providers, selected);
    }

    /** Applies the compact call's retry budget at the invocation boundary. */
    public static ChatModel createCompactModel(ModelProviderRegistry<ChatModel> providers, ModelConfig config) {
        if (config.getMaxRetries() <= 0) return providers.create(config);

        DefaultChatModelInvoker invoker = new DefaultChatModelInvoker(providers.create(config));
        ModelRetryConfig retry = ModelRetryConfig.builder().enabled(true).maxRetries(config.getMaxRetries())
                .initialDelay(Duration.ofMillis(200)).maxDelay(Duration.ofSeconds(2)).build();
        return request -> {
            try {
                return invoker.invoke(() -> ModelChatCommand.builder().chatRequest(request).retryConfig(retry).build());
            } catch (Exception error) {
                if (error instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("Unexpected checked compaction failure", error);
            }
        };
    }
}
