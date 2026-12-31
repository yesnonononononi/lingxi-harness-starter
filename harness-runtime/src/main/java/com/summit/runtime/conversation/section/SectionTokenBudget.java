package com.summit.runtime.conversation.section;

import com.summit.core.compact.Tokenizer;
import com.summit.runtime.conversation.DefaultTokenizer;

/**
 * The input-token budget of one execution's context window, frozen at the first loop round,
 * together with the counter that measures rendered text against it.
 *
 * <p>A section that sizes itself by the window — the skill catalog — would otherwise be re-cut on
 * every window revision: its body would change, another context block would be appended and the
 * cached prefix would be paid for again. Freezing the number keeps such a body byte-identical for
 * the execution's whole life.</p>
 *
 * @param windowTokens input-token budget of the frozen context window; must be positive
 * @param tokenizer    counter the sections measure candidate text with; {@code null} falls back to
 *                     the framework's own estimator
 */
public record SectionTokenBudget(int windowTokens, Tokenizer tokenizer) {

    public SectionTokenBudget {
        if (windowTokens <= 0) {
            throw new IllegalArgumentException(
                    "A section token budget needs a positive window but got " + windowTokens);
        }
        tokenizer = tokenizer == null ? new DefaultTokenizer() : tokenizer;
    }

    /**
     * Whole tokens a section may spend: the given share of the frozen window, rounded down so the
     * ceiling is never exceeded by the rounding itself.
     *
     * @param ratio share of the window the section claims, e.g. {@code 0.01} for one percent
     * @return the token ceiling of that section
     */
    public int share(double ratio) {
        return (int) Math.floor(windowTokens * ratio);
    }
}
