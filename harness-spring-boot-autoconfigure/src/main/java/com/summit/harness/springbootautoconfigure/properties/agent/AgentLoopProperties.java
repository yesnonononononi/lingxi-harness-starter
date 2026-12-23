package com.summit.harness.springbootautoconfigure.properties.agent;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Loop budgets: {@code lingxi.agent.loop}.
 *
 * <p>Deliberately carries no model connection, protocol, reasoning, context-window or round-budget
 * settings. A model configuration states the connection per request; the context window (input
 * budget, compaction threshold, summarize attempts, image window) and the model-round budget are
 * stated by the request itself — on {@code AgentRequest.contextSpec} and
 * {@code AgentRequest.maxSteps} — because they belong to one run: an application knows the model's
 * real context length, and a delegated short task needs fewer rounds than a long autonomous run.
 * What remains here is what stays fixed for the whole process: how many compaction rounds may run
 * back to back, and how often usage is reported.</p>
 */
@Data
@ConfigurationProperties(prefix = "lingxi.agent.loop")
public class AgentLoopProperties {

    /**
     * How many compaction rounds may run back to back before the loop gives up on the run.
     *
     * <p>Compaction is the model asking to summarize its own history through
     * {@code compact_context}. One is healthy; several in a row means the context cannot be brought
     * under budget — the summary is not shrinking, or the work refills it immediately — and letting
     * that continue burns the whole budget without producing an answer. Counted per run, and reset
     * by any round that is not a compaction.</p>
     *
     * <p>Maps to lingxi.agent.loop.max-consecutive-compactions</p>
     */
    private int maxConsecutiveCompactions = 3;

    /**
     * How many model rounds pass between two context-usage notifications.
     *
     * <p>Usage is telemetry for the application's progress display. The interval buys fewer
     * notifications, not fewer token counts: the loop's checkpoints count the context every round
     * anyway, and the reporter only counts the messages appended since its last report. The first
     * round of a run reports at once, then every interval rounds. A value below one means every
     * round.</p>
     *
     * <p>Maps to lingxi.agent.loop.usage-report-interval</p>
     */
    private int usageReportInterval = 5;
}
