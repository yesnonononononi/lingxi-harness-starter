package com.summit.core.conf;

import java.util.Objects;

/**
 * How one request asks the model, as opposed to where it reaches it.
 *
 * <p>{@link TextModelConfig} carries both, which made "reuse this connection for another kind of work"
 * look like "reuse this configuration": context compaction inherited the chat reasoning effort and
 * thinking flags and spent the summary's output budget on thinking. Call semantics live here so a
 * caller can keep a connection and swap only the behavior — see
 * {@code RequestCompactModelResolver}, which applies the compact profile to the chat connection.
 * {@link #COMPACT} states no strength of its own; {@link #compact(String)} is the same profile with a
 * strength the caller asked for.</p>
 */
public record ModelBehavior(
        Integer maxTokens,
        String reasoningEffort,
        boolean returnThinking,
        boolean sendThinking,
        AnthropicOptions anthropicOptions) {

    /**
     * Call semantics of context summarization.
     *
     * <p>A summary is not a chat turn: it must not spend its output budget on reasoning, so it asks
     * for no effort, no thinking and no thinking replay. The framework states this itself, because
     * "how a summary is asked" is loop behavior rather than an application's model selection; an
     * application that wants different summary semantics supplies its own
     * {@code RequestCompactModelResolver} bean.</p>
     */
    public static final ModelBehavior COMPACT = new ModelBehavior(
            32768, null, false, false,
            new AnthropicOptions("disabled", null, true, null, false));

    /**
     * Call semantics of a summary that states its own thinking strength.
     *
     * <p>The strength travels as stated — preset or custom — while the summary keeps the rest of the
     * compact profile: the summary output budget, no thinking handed back or replayed, and a cached
     * prefix. Anthropic derives its thinking mode from that strength, so the profile leaves the mode
     * open here instead of forcing thinking off; a disabled block would contradict the strength the
     * caller named. An unstated strength reads as {@link #COMPACT}.</p>
     */
    public static ModelBehavior compact(String reasoningEffort) {
        if (reasoningEffort == null) return COMPACT;
        return new ModelBehavior(COMPACT.maxTokens, reasoningEffort, false, false,
                new AnthropicOptions(null, null, true, null, false));
    }

    /** The call semantics a configuration currently carries. */
    public static ModelBehavior of(TextModelConfig config) {
        Objects.requireNonNull(config, "model config");
        return new ModelBehavior(config.getMaxTokens(), config.getReasoningEffort(),
                config.isReturnThinking(), config.isSendThinking(), config.getAnthropicOptions());
    }

    /** Copies {@code connection} with this behavior; endpoint, credentials and retry settings stay untouched. */
    public TextModelConfig applyTo(TextModelConfig connection) {
        Objects.requireNonNull(connection, "model connection");
        return connection.toBuilder()
                .maxTokens(maxTokens)
                .reasoningEffort(reasoningEffort)
                .returnThinking(returnThinking)
                .sendThinking(sendThinking)
                .anthropicOptions(anthropicOptions)
                .build();
    }
}
