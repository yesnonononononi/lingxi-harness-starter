package com.summit.harness.net.anthropic;

import com.summit.core.conf.AnthropicOptions;
import com.summit.core.conf.TextModelConfig;
import com.summit.core.conf.ReasoningEffortPlan;
import com.summit.core.conf.ReasoningEffortPreset;
import com.summit.core.model.ModelProtocol;
import com.summit.core.utils.TextUtil;
import java.util.Set;

/** Maps harness effort to Anthropic adaptive or manual thinking without changing OpenAI settings. */
record AnthropicModelSettings(String thinkingType, Integer budget, int maxTokens, boolean cachePrefix, String cacheTtl,
                              boolean cacheAutomatically, String outputEffort) {
    static AnthropicModelSettings resolve(TextModelConfig config) {
        AnthropicOptions options = config.getAnthropicOptions();
        int maxTokens = config.getMaxTokens() == null
                ? ReasoningEffortPlan.DEFAULT_MAX_TOKENS : config.getMaxTokens();
        if (maxTokens <= 0) throw new IllegalArgumentException("Anthropic maxTokens must be positive");
        String effort = config.getReasoningEffort();
        // The request gate asks the same plan, so a preset and a custom strength are judged by one
        // rule set instead of two copies that drift.
        String refusal = ReasoningEffortPlan.invalidReason(ModelProtocol.ANTHROPIC, config.getModelName(), effort,
                maxTokens);
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        // Tier semantics (xhigh folding into high, the manual-generation test, the budget table) live
        // in ReasoningEffortPlan only: the business layer reads capabilities and validates configuration
        // through it, and a copy here would drift.
        String model = TextUtil.lowercaseOrNull(config.getModelName());
        boolean manualModel = ReasoningEffortPlan.manualThinking(model);
        String type = TextUtil.lowercaseOrNull(options == null ? null : options.thinkingType());
        Integer budget = options == null ? null : options.thinkingBudgetTokens();
        if (type == null) {
            type = inferredThinkingType(effort, budget, model, manualModel);
        }
        if (type != null && !Set.of("disabled", "enabled", "adaptive").contains(type)) {
            throw new IllegalArgumentException("Unsupported Anthropic thinking type: " + type);
        }
        if ("enabled".equals(type)) {
            if (budget == null) {
                budget = ReasoningEffortPlan.thinkingBudget(effort);
            }
            if (budget < 1024 || budget >= maxTokens) {
                throw new IllegalArgumentException("Anthropic thinking budget " + budget
                        + " must be at least 1024 and below maxTokens " + maxTokens);
            }
        } else if (budget != null) {
            throw new IllegalArgumentException("Anthropic thinkingBudgetTokens requires enabled thinking");
        }
        // This adapter speaks Anthropic whatever the selection declared: what a strength becomes here
        // follows the protocol of the request being built, not a field an omitted declaration leaves null.
        String outputEffort = ReasoningEffortPlan.supportsNativeEffort(model) && effort != null
                && ReasoningEffortPreset.of(effort) != ReasoningEffortPreset.NONE
                ? ReasoningEffortPlan.intensity(ModelProtocol.ANTHROPIC, effort) : null;
        return new AnthropicModelSettings(type, budget, maxTokens, options != null && options.promptCache(),
                cacheTtl(options), options != null && options.promptCacheConversation(), outputEffort);
    }

    /**
     * What to send when the caller named no thinking mode.
     *
     * <p>A model name this framework cannot classify gets no thinking block at all. An endpoint may
     * serve anything under any name, and a parameter the provider does not know is a 400 that is
     * not retried: guessing {@code adaptive} for an unreadable name is how a working chat turns into
     * a terminal failure after a model is renamed or reached through a relay alias.</p>
     */
    private static String inferredThinkingType(String effort, Integer budget, String model, boolean manualModel) {
        if (ReasoningEffortPreset.of(effort) == ReasoningEffortPreset.NONE) return "disabled";
        if (budget != null) return "enabled";
        if (effort == null) return null;
        if (manualModel) return "enabled";
        return ReasoningEffortPlan.adaptiveThinking(model) ? "adaptive" : null;
    }

    /** Anthropic sends the TTL verbatim inside every cache breakpoint, so only its two values pass. */
    private static String cacheTtl(AnthropicOptions options) {
        String ttl = TextUtil.lowercaseOrNull(options == null ? null : options.promptCacheTtl());
        if (ttl == null) return null;
        if (!Set.of("5m", "1h").contains(ttl)) {
            throw new IllegalArgumentException("Unsupported Anthropic prompt cache TTL: " + ttl);
        }
        return ttl;
    }
}
