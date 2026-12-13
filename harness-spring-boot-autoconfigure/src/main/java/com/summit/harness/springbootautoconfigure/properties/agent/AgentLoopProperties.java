package com.summit.harness.springbootautoconfigure.properties.agent;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Loop and context-budget policy: {@code lingxi.agent.loop}.
 *
 * <p>Deliberately carries no model connection, protocol or reasoning settings. A model
 * configuration states those, is supplied per request, and is the only thing that selects a wire
 * format; a loop budget says how much room the runtime gives that model, not which model it is.</p>
 */
@Data
@ConfigurationProperties(prefix = "lingxi.agent.loop")
public class AgentLoopProperties {

    /**
     * Input budget of one model request, used to size context usage and compaction.
     *
     * <p>Maps to lingxi.agent.loop.max-tokens</p>
     */
    private int maxTokens = 102400;

    /**
     * Model rounds one run may take before the loop stops it.
     *
     * <p>Maps to lingxi.agent.loop.max-iterations</p>
     */
    private int maxIterations = 50;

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
     * <p>Usage is telemetry: it is published for the application's progress display, and publishing
     * it on every round costs a token count of the whole conversation each time. One round of lag is
     * invisible to a user watching a progress bar, so the interval trades a little freshness for a
     * measurable amount of work. A value below one means every round.</p>
     *
     * <p>Maps to lingxi.agent.loop.usage-report-interval</p>
     */
    private int usageReportInterval = 5;
}
