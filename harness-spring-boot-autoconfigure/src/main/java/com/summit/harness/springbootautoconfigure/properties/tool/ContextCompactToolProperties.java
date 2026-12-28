package com.summit.harness.springbootautoconfigure.properties.tool;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Whether the model may be given the {@code compact_context} tool.
 *
 * <p>The window that decides when the runtime compacts is stated by each request on
 * {@code AgentRequest.contextSpec}, so this class only switches the tool itself: checkpoints remain
 * independent of it and compact whether or not the model was ever given a tool to call.</p>
 */
@Data
@ConfigurationProperties(prefix = "lingxi.agent.runtime.tool.context-compact")
public class ContextCompactToolProperties {

    /** Whether the model may be given the compact_context tool; checkpoints remain independent. */
    private boolean enabled = true;
}
