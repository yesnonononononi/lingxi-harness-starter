package com.summit.runtime.tool;

import com.summit.core.conversation.api.ToolCallRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Pure batch planner for {@link DefaultToolExecutionManager}.
 *
 * <p>Splits a round's requests into contiguous segments without ever reordering calls, and slices
 * each concurrent segment into bounded parallel windows.</p>
 */
final class ToolExecutionBatchPlanner {

    record ExecutionSegment(boolean concurrent, List<ToolCallRequest> requests) {
    }

    private ToolExecutionBatchPlanner() {
    }

    /**
     * Groups contiguous concurrently-eligible calls into segments while preserving request order.
     *
     * <p>A run of length 1 is marked non-concurrent so single-element runs execute inline without
     * wrapping in an async task.</p>
     */
    static List<ExecutionSegment> plan(List<ToolCallRequest> requests,
                                       Predicate<ToolCallRequest> concurrentEligible) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        Objects.requireNonNull(concurrentEligible, "concurrentEligible cannot be null");

        List<ExecutionSegment> segments = new ArrayList<>();
        List<ToolCallRequest> run = new ArrayList<>();

        for (ToolCallRequest request : requests) {
            if (concurrentEligible.test(request)) {
                run.add(request);
                continue;
            }
            if (!run.isEmpty()) {
                segments.add(new ExecutionSegment(run.size() > 1, List.copyOf(run)));
                run.clear();
            }
            segments.add(new ExecutionSegment(false, List.of(request)));
        }
        if (!run.isEmpty()) {
            segments.add(new ExecutionSegment(run.size() > 1, List.copyOf(run)));
        }

        return List.copyOf(segments);
    }

    /**
     * Slices a concurrent segment into sequential parallel windows capped at {@code configuredLimit}.
     */
    static List<List<ToolCallRequest>> windows(List<ToolCallRequest> requests, Integer configuredLimit) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        int size = requests.size();
        int limit = Math.clamp(Objects.requireNonNullElse(configuredLimit, size), 1, size);
        List<List<ToolCallRequest>> chunks = new ArrayList<>();
        for (int start = 0; start < size; start += limit) {
            int end = Math.min(start + limit, size);
            chunks.add(List.copyOf(requests.subList(start, end)));
        }
        return List.copyOf(chunks);
    }
}
