package com.summit.harness.springbootautoconfigure.properties.agent;

import com.summit.runtime.agent.AgentConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Budgets that stop a run which keeps calling a tool that cannot succeed.
 *
 * <p>Two bands, because the way out of a failure differs: an ordinary error is fixed by changing
 * the call, while a refusal is a verdict that retrying cannot fix. Each band warns at
 * {@code warn-threshold} and stops the run at {@code terminate-threshold}; the error band counts a
 * tool's consecutive failures, the rejected band counts this run's refused calls.</p>
 *
 * <p>Maps to {@code lingxi.agent.runtime.tool-failure.*}. A band left unconfigured keeps the
 * runtime default, which both bands share: warn at 15, stop at 18. A refusal is cheaper than a
 * failed execution — nothing ran — but it is not free either, and a parallel batch of calls that
 * break their own schema can refuse several times in one round, so the budget has to sit far above
 * one batch.</p>
 */
@ConfigurationProperties(prefix = "lingxi.agent.runtime.tool-failure")
public record AgentToolFailureProperties(Band error, Band rejected) {

    /** One band; both numbers must be set for the band to take effect. */
    public record Band(Integer warnThreshold, Integer terminateThreshold) {
    }

    /** The runtime policy these properties describe. */
    public AgentConfig.ToolFailurePolicy toPolicy() {
        return new AgentConfig.ToolFailurePolicy(tuning(error), tuning(rejected));
    }

    private static AgentConfig.ToolFailureTuning tuning(Band band) {
        if (band == null || band.warnThreshold() == null || band.terminateThreshold() == null) return null;
        return new AgentConfig.ToolFailureTuning(band.warnThreshold(), band.terminateThreshold());
    }
}
