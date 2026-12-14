package com.summit.core.runtime;

import com.summit.core.compact.Tokenizer;

import java.util.Objects;

/**
 * Budget governing how much process output is retained at capture time: either a character limit
 * (for database columns, UI streams, and raw process primitives) or a token limit (for LLM-facing
 * command output).
 */
public sealed interface OutputBudget permits OutputBudget.Chars, OutputBudget.Tokens {

    /** Retains every decoded character without truncation. */
    OutputBudget UNLIMITED = new Chars(Long.MAX_VALUE);

    static OutputBudget chars(long maxChars) {
        return maxChars == Long.MAX_VALUE ? UNLIMITED : new Chars(maxChars);
    }

    static OutputBudget tokens(int maxTokens, Tokenizer tokenizer) {
        return new Tokens(maxTokens, tokenizer);
    }

    /** Character-based retention budget. */
    record Chars(long maxChars) implements OutputBudget {
        public Chars {
            if (maxChars < 0) {
                throw new IllegalArgumentException("Output limit must not be negative: " + maxChars);
            }
        }
    }

    /** Token-based retention budget evaluated through {@link Tokenizer}. */
    record Tokens(int maxTokens, Tokenizer tokenizer) implements OutputBudget {
        public Tokens {
            if (maxTokens < 0) {
                throw new IllegalArgumentException("Token output limit must not be negative: " + maxTokens);
            }
            Objects.requireNonNull(tokenizer, "tokenizer must not be null");
        }
    }
}
