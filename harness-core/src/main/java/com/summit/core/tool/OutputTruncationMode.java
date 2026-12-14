package com.summit.core.tool;

/**
 * Strategy used when a tool's output exceeds {@link ToolDefinition#maxOutput()}.
 */
public enum OutputTruncationMode {
    /** Keeps the prefix up to the token budget and drops the suffix. */
    HEAD,
    /** Keeps the suffix up to the token budget and drops the prefix. */
    TAIL,
    /** Keeps both a prefix slice and a suffix slice around an explicit middle omission marker. */
    HEAD_TAIL
}
