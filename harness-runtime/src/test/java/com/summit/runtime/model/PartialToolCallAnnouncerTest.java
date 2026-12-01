package com.summit.runtime.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.ToolCallPrepareEvent;
import com.summit.core.json.ExecutionJson;
import com.summit.core.runtime.RuntimeListener;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pacing contract of the streamed tool-call argument frames.
 *
 * <p>The decider itself is only covered for delegation and interruption; everything about *when* a
 * frame goes out and *what* it carries lives here, because that is where the state lives.</p>
 */
class PartialToolCallAnnouncerTest {

    private static final Duration THROTTLE = Duration.ofMillis(120);

    @Test
    void firstFrameIsPublishedImmediatelyAndLaterOnesAreCoalesced() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(0, "call-1", "edit_file", "{\"path\":");
        fixture.announcer.announce(0, "call-1", "edit_file", "\"a.txt\",\"oldText\":");

        assertEquals(1, fixture.events.size(), "same instant is inside the throttle window");
        ToolCallPrepareEvent first = fixture.events.get(0);
        assertEquals("{\"path\":", first.getPartialArguments());
        assertEquals(0, first.getPartialArgsOffset());

        fixture.advanceMillis(200);
        fixture.announcer.announce(0, "call-1", "edit_file", "\"a\"");

        assertEquals(2, fixture.events.size());
        assertEquals("\"a.txt\",\"oldText\":\"a\"", fixture.events.get(1).getPartialArguments());
        assertEquals("{\"path\":".length(), fixture.events.get(1).getPartialArgsOffset());
    }

    @Test
    void offsetsAreContiguousAndConcatenateToTheWholeArgumentText() {
        Fixture fixture = new Fixture();
        List<String> chunks = List.of("{\"type\":", "\"REPLACE\",", "\"path\":", "\"a.txt\"}");

        for (String chunk : chunks) {
            fixture.announcer.announce(0, "call-1", "edit_file", chunk);
            fixture.advanceMillis(200);
        }

        assertEquals(chunks.size(), fixture.events.size());
        StringBuilder rebuilt = new StringBuilder();
        int expectedOffset = 0;
        for (ToolCallPrepareEvent event : fixture.events) {
            assertEquals(expectedOffset, event.getPartialArgsOffset());
            rebuilt.append(event.getPartialArguments());
            expectedOffset += event.getPartialArguments().length();
        }
        assertEquals(String.join("", chunks), rebuilt.toString());
    }

    /**
     * Anthropic announces the identity once on the block start and then sends only {@code
     * partial_json} deltas carrying {@code null} id and name; nothing may be dropped or left
     * nameless.
     */
    @Test
    void identityIsLearnedOnceAndRememberedForIdentitylessDeltas() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(3, "call-9", "write_file", null);
        fixture.announcer.announce(3, null, null, "{\"content\":");
        fixture.advanceMillis(200);
        fixture.announcer.announce(3, null, null, "\"hi\"}");

        assertEquals(2, fixture.events.size());
        assertEquals("call-9", fixture.events.get(0).getToolCallId());
        assertEquals("write_file", fixture.events.get(1).getToolName());
        assertEquals(3, fixture.events.get(0).getIndex());
    }

    /**
     * Deltas that arrive before the identity is known must be buffered, not dropped: dropping them
     * would hand consumers a JSON body with a hole in the middle.
     */
    @Test
    void deltasBeforeTheIdentityAreBufferedUntilItArrives() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(0, null, null, "{\"pa");
        assertTrue(fixture.events.isEmpty());

        fixture.announcer.announce(0, "call-1", "edit_file", "th\":\"a.txt\"}");

        assertEquals(1, fixture.events.size());
        assertEquals("{\"path\":\"a.txt\"}", fixture.events.get(0).getPartialArguments());
        assertEquals(0, fixture.events.get(0).getPartialArgsOffset());
    }

    @Test
    void incompleteIdentityNeverPublishes() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(0, "call-1", null, "{\"path\":");
        fixture.announcer.announce(1, null, "edit_file", "{\"a\":");
        fixture.advanceMillis(500);

        assertTrue(fixture.events.isEmpty(), "neither half of the identity is enough to build an event");
    }

    @Test
    void emptyDeltaNeitherPublishesNorMovesTheOffset() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(0, "call-1", "edit_file", "");
        fixture.announcer.announce(0, "call-1", "edit_file", null);
        fixture.advanceMillis(500);
        fixture.announcer.announce(0, "call-1", "edit_file", "{\"a\":");

        assertEquals(1, fixture.events.size());
        assertEquals("{\"a\":", fixture.events.get(0).getPartialArguments());
        assertEquals(0, fixture.events.get(0).getPartialArgsOffset());
    }

    @Test
    void toolCallsAreThrottledIndependentlyAndKeyedByIndex() {
        Fixture fixture = new Fixture();

        fixture.announcer.announce(0, "call-a", "edit_file", "{\"a\":1}");
        fixture.announcer.announce(1, "call-b", "write_file", "{\"b\":2}");

        assertEquals(2, fixture.events.size(), "a second tool call is not bound by the first one's window");
        assertEquals("call-a", fixture.events.get(0).getToolCallId());
        assertEquals("call-b", fixture.events.get(1).getToolCallId());
    }

    @Test
    void offsetIsSerializedAsANumber() throws Exception {
        Fixture fixture = new Fixture();
        fixture.announcer.announce(0, "call-1", "edit_file", "{\"path\":");

        ObjectMapper mapper = ExecutionJson.newObjectMapper();
        JsonNode json = mapper.readTree(mapper.writeValueAsString(fixture.events.get(0)));

        assertTrue(json.get("partialArgsOffset").isIntegralNumber());
        assertEquals(0, json.get("partialArgsOffset").intValue());
        assertEquals("{\"path\":", json.get("partialArguments").textValue());
    }

    @Test
    void nonPositiveThrottleIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> PartialToolCallAnnouncer.builder()
                .publisher(new RuntimeEventPublisher(List.of()))
                .context(context())
                .throttle(Duration.ZERO)
                .build());
    }

    private static StreamingModelResponseBehaveDecider.StreamingResponseContext context() {
        return StreamingModelResponseBehaveDecider.StreamingResponseContext.builder()
                .executionId("execution-1")
                .agentId("chatAgent")
                .responseId("1234567890123456789")
                .eventMetaData(Map.of("turnId", "9001"))
                .future(new CompletableFuture<>())
                .build();
    }

    /** Announcer plus the clock it reads, so throttling is asserted without sleeping. */
    private static final class Fixture {
        private final AtomicLong nowNanos = new AtomicLong(1_000L);
        private final List<ToolCallPrepareEvent> events = new ArrayList<>();
        private final PartialToolCallAnnouncer announcer;

        private Fixture() {
            Recorder recorder = new Recorder(events);
            this.announcer = PartialToolCallAnnouncer.builder()
                    .publisher(new RuntimeEventPublisher(List.of(recorder)))
                    .context(context())
                    .throttle(THROTTLE)
                    .clock(nowNanos::get)
                    .build();
        }

        private void advanceMillis(long millis) {
            nowNanos.addAndGet(Duration.ofMillis(millis).toNanos());
        }
    }

    private static final class Recorder implements RuntimeListener {
        private final List<ToolCallPrepareEvent> events;

        private Recorder(List<ToolCallPrepareEvent> events) {
            this.events = events;
        }

        @Override
        public int order() {
            return 0;
        }

        @Override
        public void onToolCallPrepare(ToolCallPrepareEvent event) {
            events.add(event);
        }
    }
}
