package com.summit.runtime.model;

import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.ToolCallPrepareEvent;
import lombok.AccessLevel;
import lombok.Builder;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Turns streamed tool-call argument deltas into throttled {@link ToolCallPrepareEvent}s.
 *
 * <p>The decider used to announce the first chunk of a tool call and silently drop every chunk
 * after it, which left consumers with a single {@code "{"} and no way to preview what the model was
 * about to write. This collaborator owns that whole pacing problem — coalescing buffer, minimum
 * interval between frames, published offset — so the decider keeps only one delegation line and
 * none of the state.</p>
 *
 * <p><b>Lifetime</b>: one instance per streaming attempt (the decider itself is created per
 * response), therefore cursors die with the object and there is no cleanup hook to forget. Never
 * hoist this into a long-lived bean.</p>
 *
 * <p><b>Why cursors are keyed by index instead of id</b>: providers disagree. OpenAI repeats the id
 * on the first chunk of a call and sends arguments afterwards; Anthropic announces id and name once
 * on the block start and then emits only {@code partial_json} deltas carrying {@code null} identity.
 * The tool-call index is the only value stable across both, so identity is learned once and
 * remembered on the cursor.</p>
 *
 * <p><b>Contiguous offsets</b>: a delta that arrives before the identity is known is buffered, never
 * dropped, so the published sequence is exactly the full argument text and offsets run 0, n1, n1+n2
 * and so on. A consumer may append blindly and still detect a gap.</p>
 */
final class PartialToolCallAnnouncer {

    /** Minimum interval between two frames of the same tool call. */
    static final Duration DEFAULT_THROTTLE = Duration.ofMillis(120);

    private final RuntimeEventPublisher publisher;
    private final StreamingModelResponseBehaveDecider.StreamingResponseContext context;
    private final long throttleNanos;
    private final LongSupplier clock;

    /** One cursor per tool-call index; index is unique inside a single response. */
    private final Map<Integer, Cursor> cursors = new ConcurrentHashMap<>();

    @Builder(access = AccessLevel.PACKAGE)
    PartialToolCallAnnouncer(RuntimeEventPublisher publisher,
                             StreamingModelResponseBehaveDecider.StreamingResponseContext context,
                             Duration throttle,
                             LongSupplier clock) {
        this.publisher = Objects.requireNonNull(publisher, "publisher must not be null");
        this.context = Objects.requireNonNull(context, "context must not be null");
        Duration effective = throttle == null ? DEFAULT_THROTTLE : throttle;
        if (effective.isZero() || effective.isNegative()) {
            throw new IllegalArgumentException("throttle must be positive");
        }
        this.throttleNanos = effective.toNanos();
        this.clock = clock == null ? System::nanoTime : clock;
    }

    /**
     * Feeds one streamed delta.
     *
     * <p>The first frame of a tool call is published immediately — that frame is the signal the rest
     * of the pipeline uses to open a card for the call, and delaying it would delay the whole
     * round. Later frames are coalesced until the throttle window elapses.</p>
     *
     * @param index    tool-call index inside this response; stable for the whole call
     * @param toolCallId provider id, {@code null} or blank when the provider sends it once
     * @param toolName provider name, {@code null} or blank under the same condition
     * @param delta    argument increment, may be {@code null} or empty
     */
    void announce(int index, String toolCallId, String toolName, String delta) {
        Cursor cursor = cursors.computeIfAbsent(index, ignored -> new Cursor());
        if (toolCallId != null && !toolCallId.isEmpty()) {
            cursor.toolCallId = toolCallId;
        }
        if (toolName != null && !toolName.isEmpty()) {
            cursor.toolName = toolName;
        }
        if (delta == null || delta.isEmpty()) {
            return;
        }
        // Buffer before the identity check: arguments seen before id/name must still be delivered
        // later, otherwise the consumer receives a hole in the middle of the JSON.
        cursor.pending.append(delta);
        if (cursor.toolCallId == null || cursor.toolName == null) {
            return;
        }
        long now = clock.getAsLong();
        if (cursor.announced && now - cursor.lastPublishNanos < throttleNanos) {
            return;
        }
        this.publish(index, cursor, now);
    }

    private void publish(int index, Cursor cursor, long now) {
        String chunk = cursor.pending.toString();
        this.publisher.onToolCallPreparing(ToolCallPrepareEvent.builder()
                .executionId(context.executionId())
                .responseId(context.responseId())
                .metaData(context.eventMetaData())
                .index(index)
                .agentId(context.agentId())
                .partialArguments(chunk)
                .partialArgsOffset(cursor.published)
                .toolCallId(cursor.toolCallId)
                .toolName(cursor.toolName)
                .build());
        cursor.published += chunk.length();
        cursor.pending.setLength(0);
        cursor.announced = true;
        cursor.lastPublishNanos = now;
    }

    /** Mutable per tool call state; only touched by the stream's own consumer thread. */
    private static final class Cursor {
        private String toolCallId;
        private String toolName;
        private final StringBuilder pending = new StringBuilder();
        /** Characters already published, which is also the offset of the next frame. */
        private int published;
        private long lastPublishNanos;
        private boolean announced;
    }
}
