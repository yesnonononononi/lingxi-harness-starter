package com.summit.core.conversation.event;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.Map;

/**
 * Published when an agent-loop execution is cancelled (externally stopped or interrupted) rather than
 * completing on its own.
 */
@Getter
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
public class ExecutionCancelledEvent extends AbstractEvent implements RuntimeEvent {

    /** Usage accumulated before the cancellation; {@code null} = not collected. */
    private final TokenInfo tokenInfo;
    /** Timing accumulated before the cancellation; {@code null} = not collected. */
    private final ExecutionTiming timing;
    /**
     * Why the run was cancelled — an external stop, an exhausted compaction streak, a tool that kept
     * failing — or {@code null} when the canceller recorded none.
     */
    private final String reason;

    public ExecutionCancelledEvent(String executionId, TokenInfo tokenInfo, ExecutionTiming timing,
                                   String reason, Map<String, Object> metaData) {
        super(executionId, metaData);
        this.tokenInfo = tokenInfo;
        this.timing = timing;
        this.reason = reason;
    }

    public ExecutionCancelledEvent(String executionId, TokenInfo tokenInfo, ExecutionTiming timing,
                                   Map<String, Object> metaData) {
        this(executionId, tokenInfo, timing, null, metaData);
    }

    public ExecutionCancelledEvent(String executionId, TokenInfo tokenInfo, Map<String, Object> metaData) {
        this(executionId, tokenInfo, null, metaData);
    }

    /** Compatibility constructor for callers without token usage. */
    public ExecutionCancelledEvent(String executionId, Map<String, Object> metaData) {
        this(executionId, null, null, metaData);
    }

    /** Compatibility constructor for callers without selected event metadata. */
    public ExecutionCancelledEvent(String executionId) {
        this(executionId, null, null, Map.of());
    }

    @Override
    public String type() {
        return RuntimeEventType.EXECUTION_CANCELLED.type();
    }
}
