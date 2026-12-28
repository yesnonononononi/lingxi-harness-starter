package com.summit.harness.springbootautoconfigure.config.tool;

import com.summit.harness.springbootautoconfigure.properties.tool.ContextCompactToolProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.context.annotation.Bean;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compaction tool is the only setting this auto-configuration owns.
 *
 * <p>The context window that decides when the runtime compacts moved onto the request, so nothing
 * here may publish a threshold again: a property bound here would be a second source of truth the
 * checkpoints never read.</p>
 */
class ContextCompactToolAutoConfigurationTest {

    @Test
    void toolIsOnUnlessExplicitlySwitchedOff() {
        assertTrue(new ContextCompactToolProperties().isEnabled(), "compaction is a property of a finite window");

        MapConfigurationPropertySource source = new MapConfigurationPropertySource(
                Map.of("lingxi.agent.runtime.tool.context-compact.enabled", "false"));
        ContextCompactToolProperties bound = new Binder(source)
                .bind("lingxi.agent.runtime.tool.context-compact", Bindable.of(ContextCompactToolProperties.class))
                .get();

        assertFalse(bound.isEnabled());
    }

    @Test
    void publishesTheToolAndNoCompactionThreshold() {
        List<String> beans = Arrays.stream(ContextCompactToolAutoConfiguration.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Bean.class))
                .map(Method::getName)
                .toList();

        assertEquals(List.of("contextCompactToolDefinition"), beans);
    }
}
