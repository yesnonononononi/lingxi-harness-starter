package com.summit.core.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BoundedOutputBufferTest {

    @Test
    void headModeRetainsPrefixAndAvoidsSplittingSurrogatePairs() {
        BoundedOutputBuffer buffer = new BoundedOutputBuffer(5, OutputRetention.head());
        buffer.append("abcd\uD83D\uDE00ef");

        assertTrue(buffer.isTruncated());
        assertEquals("abcd", buffer.snapshot());
    }

    @Test
    void tailModeRetainsLatestSuffixAndStripsOrphanedLowSurrogate() {
        BoundedOutputBuffer buffer = new BoundedOutputBuffer(6, OutputRetention.tail());
        buffer.append("1234\uD83D\uDE00WXYZ");

        assertTrue(buffer.isTruncated());
        String snap = buffer.snapshot();
        assertTrue(snap.endsWith("WXYZ"));
        assertFalse(Character.isLowSurrogate(snap.charAt(0)));
        assertTrue(snap.length() <= 6);
    }

    @Test
    void headTailWithinBudgetReturnsOriginalTextWithoutMarker() {
        BoundedOutputBuffer buffer = new BoundedOutputBuffer(100, OutputRetention.headAndTail(0.2d));
        buffer.append("HEADER_");
        buffer.append("BODY_");
        buffer.append("FOOTER");

        assertFalse(buffer.isTruncated());
        assertEquals("HEADER_BODY_FOOTER", buffer.snapshot());
        assertNull(BoundedOutputBuffer.splitOmissionMarker(buffer.snapshot()));
    }

    @Test
    void headTailOverBudgetRetainsHeadAndTailWithOmissionMarkerWithinCap() {
        int cap = 200;
        BoundedOutputBuffer buffer = new BoundedOutputBuffer(cap, OutputRetention.headAndTail(0.2d));
        buffer.append("HEAD_START_");
        buffer.append("M".repeat(500));
        buffer.append("_TAIL_END");

        assertTrue(buffer.isTruncated());
        String snap = buffer.snapshot();
        assertTrue(snap.length() <= cap, "snapshot length must stay within cap: " + snap.length());
        assertTrue(snap.startsWith("HEAD_START_"), snap);
        assertTrue(snap.endsWith("_TAIL_END"), snap);

        BoundedOutputBuffer.OmittedSplit split = BoundedOutputBuffer.splitOmissionMarker(snap);
        assertNotNull(split, snap);
        assertTrue(split.omittedChars() > 300);
    }

    @Test
    void tinyCapDegradesGracefullyWithoutOverflow() {
        BoundedOutputBuffer zero = new BoundedOutputBuffer(0, OutputRetention.headAndTail());
        zero.append("abc");
        assertTrue(zero.isTruncated());
        assertEquals("", zero.snapshot());

        BoundedOutputBuffer tiny = new BoundedOutputBuffer(12, OutputRetention.headAndTail());
        tiny.append("HEAD_0123456789_TAIL");
        assertTrue(tiny.isTruncated());
        assertTrue(tiny.snapshot().length() <= 12);
    }
}
