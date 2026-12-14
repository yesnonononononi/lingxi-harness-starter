package com.summit.core.runtime;

/**
 * Thread-safe bounded capture buffer shared by host and sandboxed command runners.
 */
public interface OutputCaptureBuffer {

    /** Appends a decoded text chunk while enforcing the configured retention budget. */
    void append(String text);

    /** Returns the retained text snapshot within the configured budget. */
    String snapshot();

    /** Returns whether any characters were omitted due to the configured budget. */
    boolean isTruncated();

    /** Creates the buffer implementation matching {@code budget} and {@code retention}. */
    static OutputCaptureBuffer create(OutputBudget budget, OutputRetention retention) {
        OutputBudget effective = budget == null ? OutputBudget.UNLIMITED : budget;
        if (effective instanceof OutputBudget.Chars chars) {
            return new BoundedOutputBuffer(chars.maxChars(), retention);
        }
        OutputBudget.Tokens tokens = (OutputBudget.Tokens) effective;
        return new TokenBoundedOutputBuffer(tokens.maxTokens(), tokens.tokenizer(), retention);
    }
}
