package com.summit.runtime.compact;

import com.summit.core.agent.AgentRequest;
import com.summit.core.conf.CompactModelConfig;
import com.summit.core.conf.ModelBehavior;
import com.summit.core.conf.ModelConfig;
import com.summit.core.conf.ModelRetryConfig;
import com.summit.core.conf.ReasoningEffortPlan;
import com.summit.core.conf.SensitiveDataProvider;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conf.TextModelConfig;

import java.time.Duration;
import java.util.Objects;

/**
 * Resolves the compaction call of one request from that request's own configuration reference.
 *
 * <p>There is no application-level fallback: a run that compacts carries a
 * {@code modelConfigSpec}, the same one its chat calls use, and the summary runs on the connection
 * that reference resolves to. A request without one cannot compact and says so, instead of quietly
 * borrowing a model from a properties file the caller never mentioned.</p>
 *
 * <p>Call semantics come from {@link ModelBehavior#COMPACT}: a summary must not inherit the chat
 * request's effort or thinking flags, or it spends its own output budget reasoning. A dedicated
 * compact model may state a strength of its own ({@link CompactModelConfig#reasoningEffort}); that
 * strength is judged here and applied through {@link ModelBehavior#compact(String)}, while a reused
 * chat connection has none and keeps the plain profile.</p>
 *
 * <p>Resolution stops at the configuration. Building the model and running the attempt belongs to the
 * gateway, so this class never fakes a model to carry a retry policy.</p>
 */
public final class RequestCompactModelResolver {

    private final SensitiveDataProvider<ModelConfig> configurations;

    public RequestCompactModelResolver(SensitiveDataProvider<ModelConfig> configurations) {
        this.configurations = configurations;
    }

    /**
     * The connection and the retry budget one compaction runs with.
     *
     * @param config      the configuration the summary call speaks
     * @param retryConfig the budget to apply, {@code null} when the call must not be retried
     */
    public record CompactionModel(TextModelConfig config, ModelRetryConfig retryConfig, boolean reused) {
        public CompactionModel(TextModelConfig config, ModelRetryConfig retryConfig) {
            this(config, retryConfig, true);
        }
    }

    public CompactionModel resolve(AgentRequest request) {
        Objects.requireNonNull(request, "Agent request is required for context compaction");

        SensitiveDataSpec spec = request.getModelConfigSpec();
        if (spec == null) {
            throw new IllegalStateException(
                    "Context compaction requires a request model configuration reference: modelConfigSpec is required");
        }
        if (configurations == null) {
            throw new IllegalStateException("A model configuration reference requires a SensitiveDataProvider<ModelConfig>");
        }
        ModelConfig resolved = configurations.get(spec.getId(), spec.getVersion());
        if (resolved == null) {
            throw new IllegalStateException("Model configuration revision is unavailable: id="
                    + spec.getId() + ", version=" + spec.getVersion());
        }
        TextModelConfig config = resolved.asText();

        TextModelConfig selected;
        boolean reused;
        if (config.isReuseModelForCompaction()) {
            // Connection from the request revision, call semantics from the summary profile.
            selected = ModelBehavior.COMPACT.applyTo(config);
            reused = true;
        } else if (config.getCompactModel() != null) {
            CompactModelConfig compact = config.getCompactModel();

            if (compact.baseUrl() == null || compact.baseUrl().isBlank()
                    || compact.apiKey() == null || compact.apiKey().isBlank()
                    || compact.modelName() == null || compact.modelName().isBlank()) {
                throw new IllegalArgumentException("Compact model baseUrl, apiKey and modelName must all be non-blank");
            }

            // A strength the compact connection names is judged here, once, against that model and
            // the summary output budget: the adapter must never receive a value it cannot send.
            String effortRefusal = ReasoningEffortPlan.invalidReason(config.getProtocol(), compact.modelName(),
                    compact.reasoningEffort(), ModelBehavior.COMPACT.maxTokens());
            if (effortRefusal != null) {
                throw new IllegalArgumentException(effortRefusal);
            }

            // The compact call speaks the same protocol as the request it serves: a dotted suffix in a
            // model name says nothing about the wire format. The endpoint switch travels with it for the
            // same reason: a base URL that still needs its operation path appended is stated once, by the
            // request, and the summary reaches the same endpoint its caller does.
            selected = ModelBehavior.compact(compact.reasoningEffort()).applyTo(TextModelConfig.builder()
                    .baseUrl(compact.baseUrl())
                    .apiKey(compact.apiKey())
                    .modelName(compact.modelName())
                    .protocol(config.getProtocol())
                    .timeout(config.getTimeout())
                    .maxRetries(config.getMaxRetries())
                    .appendEndpoint(compact.appendEndpoint() == null
                            ? config.getAppendEndpoint() : compact.appendEndpoint())
                    .headers(compact.headers())
                    .build());
            reused = false;
        } else {
            throw new IllegalStateException(
                    "Compaction requires either reuseModelForCompaction or a dedicated compact model configuration");
        }
        return new CompactionModel(selected, retryBudget(selected), reused);
    }

    /** Applies the compact call's retry budget at the invocation boundary. */
    private static ModelRetryConfig retryBudget(TextModelConfig config) {
        if (config.getMaxRetries() <= 0) return null;
        return ModelRetryConfig.builder().enabled(true).maxRetries(config.getMaxRetries())
                .initialDelay(Duration.ofMillis(200)).maxDelay(Duration.ofSeconds(2)).build();
    }
}
