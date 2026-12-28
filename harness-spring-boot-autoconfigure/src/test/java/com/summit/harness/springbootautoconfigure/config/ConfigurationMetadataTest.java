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
            // Kernel tool auto-configurations live here so Spring configuration metadata has one home.
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.search-tool.enabled"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.search-tool.max-matches"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.search-tool.max-output"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.search-tool.timeout"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.list-mcp-tools.enabled"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.list-mcp-tools.default-window"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.list-mcp-tools.max-window"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.read-skill.enabled"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.read-skill.max-output"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.read-skill.timeout"));
            assertTrue(metadata.contains("lingxi.agent.runtime.tool.context-compact.enabled"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.execution-finish"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.context-compact.model-threshold"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.context-compact.prune-target-ratio"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.context-compact.full-segment-count"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.context-compact.full-tool-output-cap"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.context-compact.max-summary-attempts"));
            assertFalse(metadata.contains("lingxi.agent.execution.distributed-enabled"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.read-file.enabled"));
            assertFalse(metadata.contains("lingxi.agent.runtime.tool.terminal.enabled"));
        }
    }
}
