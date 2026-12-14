package com.summit.core.runtime;

import com.summit.core.compact.Tokenizer;
import com.summit.core.compact.TruncatedText;
import com.summit.core.tool.OutputTruncation;

import java.util.ArrayDeque;
import java.util.Objects;

/**
 * Thread-safe streaming capture buffer bounded by estimated tokens via {@link Tokenizer}.
 *
 * <p>Uses a frozen prefix builder plus a bounded FIFO queue of 4KB-max chunks for the suffix so
 * memory stays proportional to {@code maxTokens} even when a child process streams indefinitely.
 * BPE sub-additivity is calibrated once before the first eviction so outputs that fit within
 * {@code maxTokens} are never falsely truncated.</p>
 */
public final class TokenBoundedOutputBuffer implements OutputCaptureBuffer {

    private static final int MAX_SLICE_CHARS = 4096;
    private static final int MIN_SLICE_CHARS = 64;
    private static final String TAIL_MARKER_PREFIX = "...[OUTPUT_TRUNCATED]...\n";

    private record Chunk(String text, int tokens) {
    }

    private record SnapshotResult(String text, boolean truncated) {
    }

    private final int maxTokens;
    private final Tokenizer tokenizer;
    private final OutputRetention retention;
    private final OutputRetention.Mode effectiveMode;
    private final int headCap;
    private final int tailCap;

    private final StringBuilder head = new StringBuilder();
    private int headTokens;
    private boolean headFull;

    private final ArrayDeque<Chunk> tailQueue = new ArrayDeque<>();
    private int tailTokens;

    private boolean truncated;
    private long omittedChars;
    private SnapshotResult cachedSnapshot;

    public TokenBoundedOutputBuffer(int maxTokens, Tokenizer tokenizer, OutputRetention retention) {
        if (maxTokens < 0) {
            throw new IllegalArgumentException("maxTokens must not be negative: " + maxTokens);
        }
        this.maxTokens = maxTokens;
        this.tokenizer = Objects.requireNonNull(tokenizer, "tokenizer must not be null");
        this.retention = retention == null ? OutputRetention.HEAD : retention;

        if (maxTokens == 0) {
            this.effectiveMode = OutputRetention.Mode.HEAD;
            this.headCap = 0;
            this.tailCap = 0;
        } else if (this.retention.mode() == OutputRetention.Mode.HEAD
                || (this.retention.mode() == OutputRetention.Mode.HEAD_TAIL && maxTokens == 1)) {
            this.effectiveMode = OutputRetention.Mode.HEAD;
            this.headCap = maxTokens;
            this.tailCap = 0;
        } else if (this.retention.mode() == OutputRetention.Mode.TAIL) {
            this.effectiveMode = OutputRetention.Mode.TAIL;
            this.headCap = 0;
            this.tailCap = maxTokens;
        } else {
            this.effectiveMode = OutputRetention.Mode.HEAD_TAIL;
            int computedHead = Math.max(1, Math.min(maxTokens - 1,
                    (int) Math.floor(maxTokens * this.retention.headRatio())));
            this.headCap = computedHead;
            this.tailCap = maxTokens - computedHead;
        }
    }

    @Override
    public synchronized void append(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        cachedSnapshot = null;
        if (maxTokens == 0) {
            truncated = true;
            omittedChars += text.length();
            return;
        }
        if (effectiveMode == OutputRetention.Mode.HEAD && headFull) {
            truncated = true;
            omittedChars += text.length();
            return;
        }
        int offset = 0;
        while (offset < text.length()) {
            int sliceCap = sliceSize();
            int end = Math.min(text.length(), offset + sliceCap);
            if (end < text.length() && end > offset + 1 && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            appendSlice(text.substring(offset, end));
            offset = end;
            if (effectiveMode == OutputRetention.Mode.HEAD && headFull && offset < text.length()) {
                truncated = true;
                omittedChars += text.length() - offset;
                return;
            }
        }
    }

    @Override
    public synchronized String snapshot() {
        return resolveSnapshot().text();
    }

    @Override
    public synchronized boolean isTruncated() {
        return resolveSnapshot().truncated();
    }

    private int sliceSize() {
        int budget = (!headFull && headCap > 0) ? headCap : Math.max(headCap, tailCap);
        return Math.min(MAX_SLICE_CHARS, Math.max(MIN_SLICE_CHARS, budget * 2));
    }

    private void appendSlice(String slice) {
        switch (effectiveMode) {
            case HEAD -> appendHeadOnly(slice);
            case TAIL -> appendTailOnly(slice);
            case HEAD_TAIL -> appendHeadAndTail(slice);
        }
    }

    private void appendHeadOnly(String slice) {
        if (headFull) {
            truncated = true;
            omittedChars += slice.length();
            return;
        }
        head.append(slice);
        headTokens += tokenizer.countText(slice);
        if (headTokens > headCap) {
            headTokens = tokenizer.countText(head.toString());
            if (headTokens > headCap) {
                headFull = true;
                truncated = true;
            }
        }
    }

    private void appendTailOnly(String slice) {
        int tokens = tokenizer.countText(slice);
        tailQueue.addLast(new Chunk(slice, tokens));
        tailTokens += tokens;
        if (!truncated && tailTokens > maxTokens) {
            String joined = joinTail();
            int actual = tokenizer.countText(joined);
            if (actual <= maxTokens) {
                tailQueue.clear();
                tailQueue.addLast(new Chunk(joined, actual));
                tailTokens = actual;
                return;
            }
            truncated = true;
        }
        if (truncated) {
            evictTailOverflow(maxTokens);
        }
    }

    private void appendHeadAndTail(String slice) {
        int tokens = tokenizer.countText(slice);
        if (!headFull) {
            head.append(slice);
            headTokens += tokens;
            if (headTokens >= headCap) {
                headTokens = tokenizer.countText(head.toString());
                if (headTokens >= headCap) {
                    headFull = true;
                }
            }
            return;
        }
        tailQueue.addLast(new Chunk(slice, tokens));
        tailTokens += tokens;
        if (!truncated && headTokens + tailTokens > maxTokens) {
            String all = head + joinTail();
            int actual = tokenizer.countText(all);
            if (actual <= maxTokens) {
                String tailJoined = joinTail();
                tailQueue.clear();
                int calibratedTail = Math.max(0, actual - headTokens);
                if (!tailJoined.isEmpty()) {
                    tailQueue.addLast(new Chunk(tailJoined, calibratedTail));
                }
                tailTokens = calibratedTail;
                return;
            }
            truncated = true;
        }
        if (truncated) {
            evictTailOverflow(tailCap);
        }
    }

    private void evictTailOverflow(int keepTokens) {
        while (tailQueue.size() > 1 && tailTokens - tailQueue.peekFirst().tokens() >= keepTokens) {
            Chunk oldest = tailQueue.removeFirst();
            tailTokens -= oldest.tokens();
            omittedChars += oldest.text().length();
        }
    }

    private String joinTail() {
        if (tailQueue.isEmpty()) {
            return "";
        }
        if (tailQueue.size() == 1) {
            return tailQueue.peekFirst().text();
        }
        StringBuilder sb = new StringBuilder();
        for (Chunk chunk : tailQueue) {
            sb.append(chunk.text());
        }
        return sb.toString();
    }

    private SnapshotResult resolveSnapshot() {
        if (cachedSnapshot == null) {
            cachedSnapshot = computeSnapshot();
        }
        return cachedSnapshot;
    }

    private SnapshotResult computeSnapshot() {
        if (maxTokens == 0) {
            return new SnapshotResult("", truncated);
        }
        return switch (effectiveMode) {
            case HEAD -> snapshotHead();
            case TAIL -> snapshotTail();
            case HEAD_TAIL -> snapshotHeadTail();
        };
    }

    private SnapshotResult snapshotHead() {
        String raw = head.toString();
        if (raw.isEmpty()) {
            return new SnapshotResult("", truncated);
        }
        if (!truncated && tokenizer.countText(raw) <= maxTokens) {
            return new SnapshotResult(raw, false);
        }
        TruncatedText clipped = tokenizer.truncate(raw, maxTokens, OutputTruncation.HEAD);
        if (clipped.truncated()) {
            return new SnapshotResult(clipped.text(), true);
        }
        // Only occurs if head itself fit within maxTokens while subsequent chunks were dropped.
        String marker = "\n...[OUTPUT_TRUNCATED]...";
        int markerTokens = tokenizer.countText(marker);
        if (maxTokens > markerTokens) {
            TruncatedText shrunk = tokenizer.truncate(raw, maxTokens - markerTokens, OutputTruncation.HEAD);
            String base = shrunk.truncated() ? shrunk.text() : shrunk.text() + marker;
            return new SnapshotResult(base, true);
        }
        return new SnapshotResult(raw, true);
    }

    private SnapshotResult snapshotTail() {
        String raw = joinTail();
        if (raw.isEmpty()) {
            return new SnapshotResult("", truncated);
        }
        if (!truncated && tokenizer.countText(raw) <= maxTokens) {
            return new SnapshotResult(raw, false);
        }
        TruncatedText clipped = tokenizer.truncate(raw, maxTokens, OutputTruncation.TAIL);
        if (clipped.truncated()) {
            return new SnapshotResult(clipped.text(), true);
        }
        int markerTokens = tokenizer.countText(TAIL_MARKER_PREFIX);
        if (maxTokens > markerTokens) {
            TruncatedText shrunk = tokenizer.truncate(raw, maxTokens - markerTokens, OutputTruncation.TAIL);
            String text = shrunk.truncated() ? shrunk.text() : TAIL_MARKER_PREFIX + shrunk.text();
            return new SnapshotResult(text, true);
        }
        return new SnapshotResult(raw, true);
    }

    private SnapshotResult snapshotHeadTail() {
        String headStr = head.toString();
        String tailStr = joinTail();
        OutputTruncation policy = OutputTruncation.headAndTail(retention.headRatio());
        if (!truncated) {
            String all = headStr + tailStr;
            if (all.isEmpty() || tokenizer.countText(all) <= maxTokens) {
                return new SnapshotResult(all, false);
            }
            TruncatedText clipped = tokenizer.truncate(all, maxTokens, policy);
            return new SnapshotResult(clipped.text(), clipped.truncated());
        }
        String source = omittedChars > 0
                ? headStr + BoundedOutputBuffer.formatMarker(omittedChars) + tailStr
                : headStr + tailStr;
        TruncatedText clipped = tokenizer.truncate(source, maxTokens, policy);
        if (clipped.truncated()) {
            return new SnapshotResult(clipped.text(), true);
        }
        // Extreme edge: evicted tail left head + marker + tail under maxTokens without further clipping;
        // call DefaultTokenizer on a slightly tightened token budget? No — marker is already present!
        return new SnapshotResult(source, true);
    }
}
