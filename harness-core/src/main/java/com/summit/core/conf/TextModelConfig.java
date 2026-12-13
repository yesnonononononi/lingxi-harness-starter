package com.summit.core.conf;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

/**
 * A selection that speaks text: chat turns and context summarization.
 *
 * <p>Everything here is about how the model is asked — output budget, reasoning effort, whether
 * thinking is returned to the caller, replayed back to the model, or streamed at all. Those facts are
 * meaningless to an image or speech endpoint, which is why they no longer share a type with it.</p>
 */
@Getter
@Setter
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
@SuperBuilder(toBuilder = true)
@Jacksonized
public class TextModelConfig extends ModelConfig {

    private Integer maxTokens;
    @Builder.Default
    private boolean stream = false;
    /** Reasoning effort of this selection; {@code null} leaves the provider's own default. */
    private String reasoningEffort;
    /** Whether a response's thinking is handed back to the caller. */
    private boolean returnThinking;
    /** Whether earlier thinking is replayed to the model on the next round. */
    private boolean sendThinking;
    private AnthropicOptions anthropicOptions;

    /** Reuses this request's connection and model options for synchronous context summarization. */
    private boolean reuseModelForCompaction;
    /** Independent request-level connection; absent settings retain the application's compact model. */
    private CompactModelConfig compactModel;
}
