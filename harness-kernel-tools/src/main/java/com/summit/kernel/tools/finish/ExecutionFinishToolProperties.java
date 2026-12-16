package com.summit.kernel.tools.finish;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of the {@code execution_finish} entry. */
@Data
@ConfigurationProperties(prefix = "lingxi.agent.runtime.tool.execution-finish")
public class ExecutionFinishToolProperties {

    /** Whether the entry is registered at all. */
    private boolean enabled = true;
}
