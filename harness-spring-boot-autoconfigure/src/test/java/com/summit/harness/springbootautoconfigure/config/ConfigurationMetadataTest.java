package com.summit.harness.springbootautoconfigure.config;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigurationMetadataTest {

    @Test
    void publishesAgentConfigurationMetadata() throws Exception {
        try (InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("META-INF/spring-configuration-metadata.json")) {
            assertNotNull(stream, "Spring configuration metadata must be packaged");
            String metadata = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            // Model connections are named per request, so no application-level model properties remain.
            // The model-round budget moved onto the request as well (AgentRequest.maxSteps), so the loop
            // properties no longer publish an iteration limit.
            assertFalse(metadata.contains("lingxi.agent.loop.max-iterations"));
            assertTrue(metadata.contains("lingxi.agent.loop.max-consecutive-compactions"));
            // The context window and the inline image window are stated by each request, so neither
            // publishes an application-level property any more.
            assertFalse(metadata.contains("lingxi.agent.loop.max-tokens"));
            assertFalse(metadata.contains("lingxi.agent.runtime.image-window.max-images"));
            // The kernel tools moved to harness-kernel-tools and publish their own metadata; their
            // keys are asserted there, by the module that owns them.
            assertTrue(!metadata.contains("lingxi.agent.runtime.tool.context-compact.enabled"));
            assertTrue(!metadata.contains("lingxi.agent.runtime.tool.search-tool.enabled"));
            assertTrue(!metadata.contains("lingxi.agent.execution.distributed-enabled"));
            assertTrue(!metadata.contains("lingxi.agent.runtime.tool.read-file.enabled"));
            assertTrue(!metadata.contains("lingxi.agent.runtime.tool.terminal.enabled"));
        }
    }
}
