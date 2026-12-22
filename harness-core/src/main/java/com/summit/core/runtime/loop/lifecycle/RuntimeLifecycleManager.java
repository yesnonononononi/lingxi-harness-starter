package com.summit.core.runtime.loop.Lifecycle;

import com.summit.core.agent.Execution;


/** Notifications for framework-owned transitions. Implementations must not mutate execution state. */
public interface RuntimeLifecycleManager {

    void onStart(Execution execution);

    void onCancel(Execution execution);

    void onSuspend(Execution execution);

    void onComplete(Execution execution);

    void onError(Execution execution, Exception e);

    void onResume(Execution snapshot);

    /** Records an audit when a caller owns publication of the terminal lifecycle event. */
    default void recordTokenAudit(Execution execution) {
    }
}
