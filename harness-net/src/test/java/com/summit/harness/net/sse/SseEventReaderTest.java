package com.summit.harness.net.sse;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PipedReader;
import java.io.PipedWriter;
import java.io.StringReader;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Frame boundaries of the SSE reader: what closes a frame, and what a frame still carries.
 *
 * <p>Each case pins one rule of the dispatch format - multi-line data, a single stripped leading
 * space, comments kept as heartbeats, the fields a reconnecting client needs, and the frame still
 * in flight when the stream ends.</p>
 */
class SseEventReaderTest {

    @Test
    void dataLinesAreJoinedWithNewlines() throws IOException {
        try (SseEventReader reader = reader("data: first\ndata: second\n\n")) {
            SseFrame frame = reader.next().orElseThrow();
            assertEquals("first\nsecond", frame.data());
            assertEquals(List.of(), frame.comments());
            assertTrue(reader.next().isEmpty());
        }
    }

    @Test
    void oneLeadingSpaceIsStrippedAndEveryOtherCharacterIsKept() throws IOException {
        try (SseEventReader reader = reader("data:  indented\ndata: padded \ndata:plain\n\n")) {
            assertEquals(" indented\npadded \nplain", reader.next().orElseThrow().data());
        }
    }

    @Test
    void aDataFieldWithoutAValueStillDispatchesAFrame() throws IOException {
        try (SseEventReader reader = reader("data\n\n")) {
            SseFrame frame = reader.next().orElseThrow();
            assertEquals("", frame.data());
            assertEquals(SseFrame.MESSAGE_EVENT, frame.event());
            assertTrue(reader.next().isEmpty());
        }
    }

    @Test
    void theEventFieldNamesTheFrame() throws IOException {
        try (SseEventReader reader = reader("event: update\ndata: payload\n\ndata: unnamed\n\n")) {
            SseFrame named = reader.next().orElseThrow();
            assertEquals("update", named.event());
            assertEquals("payload", named.data());
            assertEquals(SseFrame.MESSAGE_EVENT, reader.next().orElseThrow().event());
        }
    }

    @Test
    void commentLinesAreDeliveredAsHeartbeatsRatherThanDropped() throws IOException {
        try (SseEventReader reader = reader(": keep-alive\n\n: ping\ndata: payload\n\n")) {
            SseFrame heartbeat = reader.next().orElseThrow();
            assertTrue(heartbeat.heartbeat());
            assertEquals(List.of(" keep-alive"), heartbeat.comments());
            assertEquals("", heartbeat.data());

            SseFrame payload = reader.next().orElseThrow();
            assertFalse(payload.heartbeat());
            assertEquals(List.of(" ping"), payload.comments());
            assertEquals("payload", payload.data());
        }
    }

    @Test
    void idAndRetryAreCarriedAndTheLastEventIdSurvivesAcrossFrames() throws IOException {
        try (SseEventReader reader = reader("id: 42\nretry: 3000\ndata: one\n\ndata: two\n\nid:\ndata: three\n\n")) {
            SseFrame first = reader.next().orElseThrow();
            assertEquals("42", first.id());
            assertEquals(Long.valueOf(3000L), first.retry());
            assertEquals("42", reader.lastEventId());

            SseFrame second = reader.next().orElseThrow();
            assertNull(second.id());
            assertNull(second.retry());
            assertEquals("42", reader.lastEventId());

            assertEquals("", reader.next().orElseThrow().id());
            assertEquals("", reader.lastEventId());
        }
    }

    @Test
    void anUnusableIdIsDroppedAndAMalformedRetryLeavesTheFramePayloadIntact() throws IOException {
        try (SseEventReader reader = reader("id: 1\u00002\nretry: soon\ndata: kept\n\nretry: 1500\n\n")) {
            SseFrame kept = reader.next().orElseThrow();
            assertNull(kept.id());
            assertNull(kept.retry());
            assertEquals("kept", kept.data());
            assertNull(reader.lastEventId());

            SseFrame suggestion = reader.next().orElseThrow();
            assertEquals(Long.valueOf(1500L), suggestion.retry());
            assertEquals("", suggestion.data());
        }
    }

    @Test
    void theFrameInFlightWhenTheStreamEndsIsStillDelivered() throws IOException {
        try (SseEventReader reader = reader("event: done\ndata: last")) {
            SseFrame frame = reader.next().orElseThrow();
            assertEquals("done", frame.event());
            assertEquals("last", frame.data());
            assertTrue(reader.next().isEmpty());
        }
    }

    @Test
    void blankLinesAndUnknownFieldsNeverProduceAFrame() throws IOException {
        try (SseEventReader reader = reader("\n\nfoo: ignored\n\nretry: 5s\n\ndata: kept\n\n")) {
            assertEquals("kept", reader.next().orElseThrow().data());
            assertTrue(reader.next().isEmpty());
        }
    }

    @Test
    void carriageReturnAndCrLfTerminateLinesLikeLineFeed() throws IOException {
        try (SseEventReader reader = reader("data: a\r\ndata: b\r\n\r\ndata: c\r\r")) {
            assertEquals("a\nb", reader.next().orElseThrow().data());
            assertEquals("c", reader.next().orElseThrow().data());
            assertTrue(reader.next().isEmpty());
        }
    }

    @Test
    void closingTheReaderUnblocksAReadWaitingOnAnotherThread() throws Exception {
        PipedWriter writer = new PipedWriter();
        SseEventReader reader = new SseEventReader(new PipedReader(writer));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicBoolean returnedNormally = new AtomicBoolean();
        AtomicReference<IOException> failure = new AtomicReference<>();

        Thread worker = Thread.ofVirtual().start(() -> {
            started.countDown();
            try {
                reader.next();
                returnedNormally.set(true);
            } catch (IOException error) {
                failure.set(error);
            } finally {
                finished.countDown();
            }
        });

        assertTrue(started.await(5, TimeUnit.SECONDS));
        reader.close();
        assertTrue(finished.await(5, TimeUnit.SECONDS), "a closed stream must not leave the read waiting");
        assertFalse(returnedNormally.get());
        assertNotNull(failure.get());
        writer.close();
    }

    private static SseEventReader reader(String wire) {
        return new SseEventReader(new StringReader(wire));
    }
}
