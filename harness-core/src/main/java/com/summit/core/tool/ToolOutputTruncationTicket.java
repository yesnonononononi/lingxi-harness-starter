package com.summit.core.tool;

import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import lombok.NonNull;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Truncation ticket of one tool call.
 *
 * <p>It lets an interceptor that reads the full output from the call result learn what the budget is
 * about to do with it — and persist or report that full output — without the budget moving: the
 * outermost interceptor hands the ticket out in {@code onBeforeToolExecution}, the first consumer
 * freezes the clipped result together with the identity of the text it was computed for, and that
 * same interceptor's {@code onAfterToolExecution} settles what leaves the tool layer. Consuming is
 * an observation: the settled text is written by that interceptor, so a consumer never writes the
 * preview back itself.
 *
 * <p>A consumer must declare an {@code order()} above {@code LoopInterceptor.OUTERMOST}, because its
 * {@code onAfterToolExecution} has to run before the default interceptor settles the output and
 * {@code OUTERMOST} is taken by that interceptor; hooks of equal order follow injection order,
 * which guarantees nothing here.
 *
 * <p>Freezing keeps the untouched path to a single {@link Tokenizer#truncate} call. A consumer that
 * rewrites the output afterwards (masking a secret, trimming the text) is recognised by the digest,
 * so the final pass recomputes instead of writing a stale snapshot back; a rewritten text that now
 * fits the budget is returned unchanged by {@link Tokenizer#truncate}, which makes shrinking
 * idempotent rather than a second truncation.
 *
 * <p>One ticket belongs to one {@code ToolExecution} and to one thread from
 * {@code onBeforeToolExecution} through {@code onAfterToolExecution}, so the frozen state is written
 * once and never guarded.
 */
public class ToolOutputTruncationTicket {

    private static final int NULL_SOURCE_LENGTH = -1;
    private static final byte[] NO_DIGEST = new byte[0];

    private final Tokenizer tokenizer;
    private final int maxOutput;
    private final OutputTruncation outputTruncation;

    /** Frozen result of the first consumption; {@code null} until then, never cleared. */
    private FrozenSnapshot frozen;

    public ToolOutputTruncationTicket(@NonNull Tokenizer tokenizer, int maxOutput, OutputTruncation outputTruncation) {
        this.tokenizer = tokenizer;
        this.maxOutput = maxOutput;
        this.outputTruncation = outputTruncation;
    }

    /**
     * Consumes the ticket against the full output and returns the clipped preview of it.
     *
     * <p>The first call truncates and freezes; every later call answers with that same result
     * instead of estimating the text again and ignores its argument, so a second consumer of one
     * call asks {@link #isConsumed()} first when it cannot tell what was already settled.</p>
     *
     * @param sourceText the output the tool produced, may be {@code null}
     * @return the clipping result, the same instance on repeated calls
     */
    public TruncatedText consume(String sourceText) {
        if (this.frozen != null) {
            return this.frozen.truncatedText();
        }
        TruncatedText clipped = this.tokenizer.truncate(sourceText, this.maxOutput, this.outputTruncation);
        if (sourceText == null) {
            this.frozen = new FrozenSnapshot(NULL_SOURCE_LENGTH, NO_DIGEST, clipped);
        } else {
            this.frozen = new FrozenSnapshot(sourceText.length(), sha256(sourceText), clipped);
        }
        return clipped;
    }

    /**
     * Settles the text that actually leaves the tool layer.
     *
     * <p>An unconsumed ticket applies the budget here directly. A consumed one reuses its frozen
     * result only while the current text is still the text that was truncated; any rewrite in
     * between makes the digest disagree and the current text is truncated instead, so an earlier
     * snapshot can never overwrite newer content.</p>
     *
     * @param currentText the tool output as it stands before the budget is applied
     * @return the text to send onward, with its truncation metadata
     */
    public TruncatedText resolveFinal(String currentText) {
        if (this.frozen != null && matchesSource(currentText)) {
            return this.frozen.truncatedText();
        }
        return this.tokenizer.truncate(currentText, this.maxOutput, this.outputTruncation);
    }

    /** Whether {@link #consume(String)} already ran for this call. */
    public boolean isConsumed() {
        return this.frozen != null;
    }

    /**
     * Whether {@code currentText} is the text the frozen result was computed for.
     *
     * <p>{@code null} and {@code ""} match independently so rewriting one into the other is not
     * hidden by a shared digest. For non-null text the length is compared first: masking a secret
     * or trimming the text changes it and answers the question without hashing anything. Only an
     * equal-length rewrite reaches the digest.</p>
     */
    public boolean matchesSource(String currentText) {
        if (this.frozen == null) {
            return false;
        }
        if (currentText == null) {
            return this.frozen.sourceLength() == NULL_SOURCE_LENGTH;
        }
        if (currentText.length() != this.frozen.sourceLength()) {
            return false;
        }
        return MessageDigest.isEqual(this.frozen.sourceSha256(), sha256(currentText));
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is mandatory for every JCA provider, so there is no runtime path into this branch.
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** The clipping result together with the identity of the text it was computed for. */
    private record FrozenSnapshot(int sourceLength, byte[] sourceSha256, TruncatedText truncatedText) {
    }
}
