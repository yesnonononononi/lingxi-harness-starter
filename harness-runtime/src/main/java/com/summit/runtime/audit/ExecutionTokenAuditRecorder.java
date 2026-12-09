package com.summit.runtime.audit;

import com.summit.core.agent.Execution;
import com.summit.core.agent.ExecutionState;
import com.summit.core.audit.TokenAuditor;
import com.summit.core.conversation.event.AgentTokenAuditFailedEvent;
import com.summit.core.conversation.event.AgentTokenAuditRecordedEvent;
import com.summit.core.conversation.event.RuntimeEventPublisher;
import com.summit.core.conversation.event.TokenInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;

/**
 * Records and publishes the audit of an execution whose context has settled.
 *
 * <p>Terminal states are the obvious cases. {@link ExecutionState#SUSPENDED} is audited too: that is
 * the moment the run sits waiting for an approval, and the user staring at the panel should see what
 * the context costs right now rather than a number from the previous run. Later terminal audits for
 * the same execution arrive with a newer timestamp and overwrite this snapshot downstream.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class ExecutionTokenAuditRecorder {
    private final TokenAuditor tokenAuditor;
    private final RuntimeEventPublisher eventPublisher;

    public void record(Execution execution) {
        if (!isAuditable(execution.getExecutionState())) {
            return;
        }
        try {
            var audit = tokenAuditor.analysis(execution);
            eventPublisher.onAuditRecorded(new AgentTokenAuditRecordedEvent(
                    execution.getId(), execution.getExecutionState(), TokenInfo.from(execution.getTokenUsage()),
                    audit, Instant.now(), execution.eventMetaData()));
        } catch (RuntimeException e) {
            log.warn("Execution token audit failed: executionId={}", execution.getId(), e);
            try {
                eventPublisher.onAuditFailed(new AgentTokenAuditFailedEvent(
                        execution.getId(), execution.getExecutionState(), e.getClass().getName(), e.getMessage(),
                        Instant.now(), execution.eventMetaData()));
            } catch (RuntimeException publishFailure) {
                log.warn("Failed to publish token audit failure: executionId={}", execution.getId(), publishFailure);
            }
        }
    }

    private static boolean isAuditable(ExecutionState state) {
        return state != null && (state.isTerminal() || state == ExecutionState.SUSPENDED);
    }
}
