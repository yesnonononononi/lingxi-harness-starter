package com.summit.harness.springbootautoconfigure.properties.agent;

import com.summit.runtime.agent.AgentConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Binding of {@code lingxi.agent.runtime.tool-failure.*} onto the runtime policy. */
class AgentToolFailurePropertiesTest {

    @Test
    void bindsBothBandsFromTheRuntimePrefix() {
        try (AnnotationConfigApplicationContext context = contextOf(Map.of(
                "lingxi.agent.runtime.tool-failure.error.warn-threshold", "3",
                "lingxi.agent.runtime.tool-failure.error.terminate-threshold", "5",
                "lingxi.agent.runtime.tool-failure.rejected.warn-threshold", "1",
                "lingxi.agent.runtime.tool-failure.rejected.terminate-threshold", "2"))) {

            AgentConfig.ToolFailurePolicy policy = context.getBean(AgentToolFailureProperties.class).toPolicy();

            assertEquals(3, policy.error().warnThreshold());
            assertEquals(5, policy.error().terminateThreshold());
            assertEquals(1, policy.rejected().warnThreshold());
            assertEquals(2, policy.rejected().terminateThreshold());
        }
    }

    @Test
    void unconfiguredBandsKeepTheRuntimeDefaults() {
        try (AnnotationConfigApplicationContext context = contextOf(Map.of())) {
            assertEquals(AgentConfig.ToolFailurePolicy.DEFAULT,
                    context.getBean(AgentToolFailureProperties.class).toPolicy());
        }
    }

    @Test
    void halfConfiguredBandKeepsTheDefaultInsteadOfGuessing() {
        try (AnnotationConfigApplicationContext context = contextOf(Map.of(
                "lingxi.agent.runtime.tool-failure.error.warn-threshold", "3"))) {

            AgentConfig.ToolFailurePolicy policy = context.getBean(AgentToolFailureProperties.class).toPolicy();

            assertEquals(AgentConfig.ToolFailurePolicy.DEFAULT.error(), policy.error(),
                    "a band needs both numbers to replace the default");
        }
    }

    private static AnnotationConfigApplicationContext contextOf(Map<String, Object> properties) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("toolFailure", properties));
        context.register(Binding.class);
        context.refresh();
        return context;
    }

    @EnableConfigurationProperties(AgentToolFailureProperties.class)
    static class Binding {
    }
}
