package com.summit.harness.springbootautoconfigure.config.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.tool.*;
import com.summit.kernel.tools.gateway.CallToolExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallToolAutoConfigurationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void theRegisteredDefinitionCarriesAStaticSchemaAndASerialPolicy() throws Exception {
        ToolDefinition<CallToolExecutor> definition = new CallToolAutoConfiguration()
                .callToolDefinition(provider(new ToolRegistry(List.of())));

        assertEquals(CallToolExecutor.NAME, definition.name());
        assertEquals(ToolGateway.NAME, definition.name());
        assertEquals(ConcurrentPolicy.SERIAL, definition.concurrentPolicy(),
                "a remote tool's side effects are unknown, so a gateway call never runs concurrently");
        assertTrue(definition.hasSideEffects());

        // The declaration sits at the head of the prompt: nothing about the run may leak into it.
        JsonNode schema = objectMapper.readTree(definition.parametersJsonSchema());
        assertEquals("object", schema.get("type").asText());
        assertEquals("name", schema.get("required").get(0).asText());
        assertTrue(schema.get("properties").has(ToolGateway.TOOL_NAME_FIELD));
        assertTrue(schema.get("properties").has(ToolGateway.ARGUMENTS_FIELD));
        assertTrue(definition.description().contains(ToolGateway.DISCOVERY_TOOL),
                "the description must point at the lookup entry");
    }

    private static ObjectProvider<ToolRegistry> provider(ToolRegistry registry) {
        return new ObjectProvider<>() {
            @Override
            public ToolRegistry getObject() {
                return registry;
            }

            @Override
            public ToolRegistry getObject(Object... args) {
                return registry;
            }

            @Override
            public ToolRegistry getIfAvailable() {
                return registry;
            }

            @Override
            public ToolRegistry getIfUnique() {
                return registry;
            }
        };
    }
}
