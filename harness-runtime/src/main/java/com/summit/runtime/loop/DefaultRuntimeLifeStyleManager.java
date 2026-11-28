package com.summit.runtime.loop;

import com.summit.core.agent.Execution;
import com.summit.core.conversation.event.*;
import com.summit.core.runtime.loop.lifestyle.RuntimeLifeStyleManager;
import com.summit.runtime.audit.ExecutionTokenAuditRecorder;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@AllArgsConstructor
public class DefaultRuntimeLifeStyleManager implements RuntimeLifeStyleManager {
    private final RuntimeEventPublisher runtimeEventPublisher;
    private final ExecutionTokenAuditRecorder tokenAuditRecorder;

    public DefaultRuntimeLifeStyleManager(RuntimeEventPublisher runtimeEventPublisher) {
        this(runtimeEventPublisher, null);
    }

    @Override
    public void onStart(Execution execution) {
        this.runtimeEventPublisher.onExecutionStart(new ExecutionStartEvent(execution.getId(), execution.eventMetaData()));
    }

    @Override
    public void onCancel(Execution execution) {
        log.warn("【agent-loop】process is cancelled: {} reason={}", execution.getId(),
                execution.getCancellationReason());
        this.runtimeEventPublisher.onExecutionCancelled(
                new ExecutionCancelledEvent(execution.getId(), TokenInfo.from(execution.getTokenUsage()),
                        execution.toTiming(), execution.getCancellationReason(), execution.eventMetaData()));
        recordTokenAudit(execution);
    }

    @Override
    public void onSuspend(Execution execution) {
        log.warn("【agent-loop】process is suspended: {}", execution.getId());
        this.runtimeEventPublisher.onExecutionSuspended(new ExecutionSuspendedEvent(execution.getId(), execution.eventMetaData()));
        recordTokenAudit(execution);
    }

    @Override
    public void onComplete(Execution execution) {
        this.runtimeEventPublisher.onExecutionComplete(
                new ExecutionCompleteEvent(execution.getId(), TokenInfo.from(execution.getTokenUsage()),
                        execution.toTiming(), execution.eventMetaData()));
        recordTokenAudit(execution);
    }

    @Override
    public void onError(Execution execution, Exception e) {
        log.error("【agent-loop】process error: {}", execution.getId(), e);
        this.runtimeEventPublisher.onExecutionError(
                new ExecutionErrorEvent(e.getMessage(), null, execution.getId(),
                        TokenInfo.from(execution.getTokenUsage()), execution.toTiming(), execution.eventMetaData()));
        recordTokenAudit(execution);
    }

    @Override
    public void onResume(Execution snapshot) {
        log.info("【agent-loop】process is resumed: {}", snapshot.getId());
        this.runtimeEventPublisher.onExecutionResumed(new ExecutionResumedEvent(snapshot.getId(), snapshot.eventMetaData()));
    }

    @Override
    public void recordTokenAudit(Execution execution) {
        if (tokenAuditRecorder != null) {
            tokenAuditRecorder.record(execution);
        }
    }
}
