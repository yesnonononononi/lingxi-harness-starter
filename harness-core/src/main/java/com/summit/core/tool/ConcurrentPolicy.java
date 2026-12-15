package com.summit.core.tool;

/**
 * Batch concurrency policy for a tool.
 *
 * <p>Controls only whether neighboring calls in a batch may run concurrently. Side effects and
 * read-only workspace access are declared independently via {@link ToolDefinition#hasSideEffects()}.</p>
 */
public enum ConcurrentPolicy {
    /** Never runs concurrently with neighboring calls; acts as a serial barrier within a batch. */
    SERIAL,
    /** May run concurrently with adjacent {@code CONCURRENT} calls when {@code timeout > 0}. */
    CONCURRENT
}
