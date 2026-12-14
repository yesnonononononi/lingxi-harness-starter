package com.summit.core.runtime;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Thread-safe bounded character capture buffer supporting {@link OutputRetention.Mode#HEAD},
 * {@link OutputRetention.Mode#TAIL}, and {@link OutputRetention.Mode#HEAD_TAIL}.
 *
 * <p>Memory stays strictly {@code O(min(maxChars, actualOutput))} regardless of how much output a
 * child process produces.</p>
 */
public final class BoundedOutputBuffer implements OutputCaptureBuffer {

    private static final int INITIAL_RING_CAPACITY = 4096;
    private static final String OMISSION_PREFIX = "\n...[OUTPUT_TRUNCATED: omitted ";
    private static final String OMISSION_SUFFIX = " chars]...\n";
    private static final Pattern OMISSION_PATTERN = Pattern.compile(
            Pattern.quote(OMISSION_PREFIX) + "(\\d+)" + Pattern.quote(OMISSION_SUFFIX));

    private final long maxChars;
    private final int cap;
    private final OutputRetention retention;
    private final int headCap;
    private final int tailCap;

    private final StringBuilder head = new StringBuilder();
    private boolean headFull;

    private char[] tailRing = new char[0];
    private int tailStart;
    private int tailSize;

    private boolean truncated;
    private long omittedChars;

    /** Result of splitting an output previously clipped in {@link OutputRetention.Mode#HEAD_TAIL}. */
    public record OmittedSplit(String head, String tail, long omittedChars) {
    }

    public BoundedOutputBuffer(long maxChars, OutputRetention retention) {
        if (maxChars < 0) {
            throw new IllegalArgumentException("maxChars must not be negative: " + maxChars);
        }
        this.maxChars = maxChars;
        this.retention = retention == null ? OutputRetention.HEAD : retention;
        this.cap = (int) Math.min(maxChars, Integer.MAX_VALUE);

        if (maxChars == Long.MAX_VALUE || cap == 0 || this.retention.mode() == OutputRetention.Mode.HEAD) {
            this.headCap = cap;
            this.tailCap = 0;
        } else if (this.retention.mode() == OutputRetention.Mode.TAIL) {
            this.headCap = 0;
            this.tailCap = cap;
        } else if (cap == 1) {
            this.headCap = 1;
            this.tailCap = 0;
        } else {
            int computedHead = Math.max(1, Math.min(cap - 1, (int) Math.floor(cap * this.retention.headRatio())));
            this.headCap = computedHead;
            this.tailCap = cap - computedHead;
        }
    }

    /** Appends a decoded text chunk while enforcing the configured retention budget. */
    @Override
    public synchronized void append(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (maxChars == Long.MAX_VALUE) {
            head.append(text);
            return;
        }
        if (cap == 0) {
            truncated = true;
            omittedChars += text.length();
            return;
        }
        switch (retention.mode()) {
            case HEAD -> appendHeadOnly(text);
            case TAIL -> appendTailRing(text, 0);
            case HEAD_TAIL -> appendHeadAndTail(text);
        }
    }

    /** Returns the retained text snapshot, never exceeding {@code maxChars}. */
    @Override
    public synchronized String snapshot() {
        if (maxChars == Long.MAX_VALUE) {
            return head.toString();
        }
        if (cap == 0) {
            return "";
        }
        return switch (retention.mode()) {
            case HEAD -> head.toString();
            case TAIL -> readTail(truncated);
            case HEAD_TAIL -> snapshotHeadAndTail();
        };
    }

    /** Returns whether any characters were omitted due to the configured budget. */
    @Override
    public synchronized boolean isTruncated() {
        return truncated;
    }

    /** Splits a string containing the buffer's middle omission marker, or {@code null} if absent. */
    public static OmittedSplit splitOmissionMarker(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Matcher matcher = OMISSION_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        long omitted = Long.parseLong(matcher.group(1));
        return new OmittedSplit(text.substring(0, matcher.start()), text.substring(matcher.end()), omitted);
    }

    private void appendHeadOnly(String text) {
        if (headFull) {
            truncated = true;
            omittedChars += text.length();
            return;
        }
        int room = headCap - head.length();
        if (text.length() <= room) {
            head.append(text);
            return;
        }
        int keep = room;
        if (keep > 0 && Character.isHighSurrogate(text.charAt(keep - 1))) {
            keep--;
        }
        if (keep > 0) {
            head.append(text, 0, keep);
        }
        headFull = true;
        truncated = true;
        omittedChars += text.length() - keep;
    }

    private void appendHeadAndTail(String text) {
        if (tailCap == 0) {
            appendHeadOnly(text);
            return;
        }
        if (headFull) {
            appendTailRing(text, 0);
            return;
        }
        int room = headCap - head.length();
        if (text.length() <= room) {
            head.append(text);
            if (head.length() == headCap) {
                headFull = true;
            }
            return;
        }
        int takeHead = room;
        if (takeHead > 0
                && Character.isHighSurrogate(text.charAt(takeHead - 1))
                && Character.isLowSurrogate(text.charAt(takeHead))) {
            takeHead--;
        }
        if (takeHead > 0) {
            head.append(text, 0, takeHead);
        }
        headFull = true;
        appendTailRing(text, takeHead);
    }

    private void appendTailRing(String text, int offset) {
        int len = text.length() - offset;
        if (len <= 0) {
            return;
        }
        if (tailCap <= 0) {
            truncated = true;
            omittedChars += len;
            return;
        }
        if (len >= tailCap) {
            // The incoming slice alone fills or exceeds the entire ring; only the last tailCap chars survive.
            ensureRingCapacity(tailCap);
            omittedChars += tailSize + (len - tailCap);
            if (tailSize > 0 || len > tailCap) {
                truncated = true;
            }
            int srcStart = text.length() - tailCap;
            text.getChars(srcStart, text.length(), tailRing, 0);
            tailStart = 0;
            tailSize = tailCap;
            return;
        }
        ensureRingCapacity(Math.min(tailCap, tailSize + len));
        for (int i = offset; i < text.length(); i++) {
            char c = text.charAt(i);
            if (tailSize < tailCap) {
                int writeIdx = (tailStart + tailSize) % tailRing.length;
                tailRing[writeIdx] = c;
                tailSize++;
            } else {
                tailRing[tailStart] = c;
                tailStart = (tailStart + 1) % tailRing.length;
                omittedChars++;
                truncated = true;
            }
        }
    }

    private void ensureRingCapacity(int needed) {
        if (tailRing.length >= needed) {
            return;
        }
        int nextCap = tailRing.length == 0 ? INITIAL_RING_CAPACITY : tailRing.length * 2;
        while (nextCap < needed && nextCap < tailCap) {
            nextCap = Math.min(tailCap, nextCap * 2);
        }
        nextCap = Math.min(tailCap, Math.max(nextCap, needed));
        char[] resized = new char[nextCap];
        for (int i = 0; i < tailSize; i++) {
            resized[i] = tailRing[(tailStart + i) % tailRing.length];
        }
        tailRing = resized;
        tailStart = 0;
    }

    private String readTail(boolean dropLeadingLowSurrogate) {
        if (tailSize == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(tailSize);
        for (int i = 0; i < tailSize; i++) {
            sb.append(tailRing[(tailStart + i) % tailRing.length]);
        }
        if (dropLeadingLowSurrogate && !sb.isEmpty() && Character.isLowSurrogate(sb.charAt(0))) {
            sb.deleteCharAt(0);
        }
        return sb.toString();
    }

    private String snapshotHeadAndTail() {
        String rawHead = head.toString();
        String rawTail = readTail(truncated);
        if (!truncated) {
            return rawHead + rawTail;
        }

        int surrogateTrimmed = 0;
        if (!rawHead.isEmpty() && Character.isHighSurrogate(rawHead.charAt(rawHead.length() - 1))) {
            rawHead = rawHead.substring(0, rawHead.length() - 1);
            surrogateTrimmed++;
        }
        // Account for any leading low surrogate stripped by readTail when tail was overwritten.
        int tailSurrogateDiff = tailSize - rawTail.length();
        long baseOmitted = omittedChars + surrogateTrimmed + tailSurrogateDiff;

        int minMarkerLen = OMISSION_PREFIX.length() + OMISSION_SUFFIX.length() + 1;
        if (cap <= minMarkerLen + 2) {
            // Budget too tiny for the marker: pack surrogate-safe head + tail within cap.
            return packWithoutMarker(rawHead, rawTail);
        }

        int headEnd = rawHead.length();
        int tailStartIdx = 0;
        long totalOmitted = baseOmitted;
        String marker = formatMarker(totalOmitted);

        for (int pass = 0; pass < 4; pass++) {
            int tailLen = rawTail.length() - tailStartIdx;
            int overflow = headEnd + marker.length() + tailLen - cap;
            if (overflow <= 0) {
                break;
            }
            int trimFromTail = Math.min(overflow, tailLen);
            tailStartIdx += trimFromTail;
            overflow -= trimFromTail;
            if (overflow > 0) {
                headEnd = Math.max(0, headEnd - overflow);
            }
            if (headEnd > 0 && Character.isHighSurrogate(rawHead.charAt(headEnd - 1))) {
                headEnd--;
            }
            if (tailStartIdx < rawTail.length() && Character.isLowSurrogate(rawTail.charAt(tailStartIdx))) {
                tailStartIdx++;
            }
            int trimmed = (rawHead.length() - headEnd) + tailStartIdx;
            totalOmitted = baseOmitted + trimmed;
            marker = formatMarker(totalOmitted);
        }

        // Guarantee strict cap compliance even in pathological digit-expansion edges.
        while (headEnd + marker.length() + (rawTail.length() - tailStartIdx) > cap) {
            if (tailStartIdx < rawTail.length()) {
                tailStartIdx++;
                if (tailStartIdx < rawTail.length() && Character.isLowSurrogate(rawTail.charAt(tailStartIdx))) {
                    tailStartIdx++;
                }
            } else if (headEnd > 0) {
                headEnd--;
                if (headEnd > 0 && Character.isHighSurrogate(rawHead.charAt(headEnd - 1))) {
                    headEnd--;
                }
            } else {
                break;
            }
            int trimmed = (rawHead.length() - headEnd) + tailStartIdx;
            marker = formatMarker(baseOmitted + trimmed);
        }

        if (headEnd + marker.length() + (rawTail.length() - tailStartIdx) > cap) {
            return packWithoutMarker(rawHead, rawTail);
        }
        return rawHead.substring(0, headEnd) + marker + rawTail.substring(tailStartIdx);
    }

    private String packWithoutMarker(String rawHead, String rawTail) {
        int keepHead = Math.min(rawHead.length(), Math.max(1, (int) Math.floor(cap * retention.headRatio())));
        if (keepHead > 0 && Character.isHighSurrogate(rawHead.charAt(keepHead - 1))) {
            keepHead--;
        }
        int keepTail = Math.min(rawTail.length(), cap - keepHead);
        int tailStartIdx = rawTail.length() - keepTail;
        if (tailStartIdx < rawTail.length() && Character.isLowSurrogate(rawTail.charAt(tailStartIdx))) {
            tailStartIdx++;
        }
        return rawHead.substring(0, keepHead) + rawTail.substring(tailStartIdx);
    }

    static String formatMarker(long omitted) {
        return OMISSION_PREFIX + omitted + OMISSION_SUFFIX;
    }
}
