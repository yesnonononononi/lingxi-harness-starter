package com.summit.core.compact;

/**
 * Outcome of clipping text to a token budget.
 *
 * @param text           resulting text (unchanged when {@code truncated} is {@code false})
 * @param truncated      whether any content was omitted to stay within the budget
 * @param originalTokens estimated token count before truncation
 * @param retainedTokens estimated token count of {@code text}
 */
public record TruncatedText(String text, boolean truncated, int originalTokens, int retainedTokens) {
}
