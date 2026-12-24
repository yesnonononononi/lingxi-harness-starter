package com.summit.core.conf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.agent.AgentRequest;
import com.summit.core.json.ExecutionJson;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ModelHeadersTest {

    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void mergeDeduplicatesCaseInsensitivelyAndDynamicOverridesStatic() {
        Map<String, String> staticHeaders = new LinkedHashMap<>();
        staticHeaders.put("X-App", "lingxi");
        staticHeaders.put("command-session-id", "static-fallback");

        Map<String, String> dynamicHeaders = Map.of(
                "Command-Session-id", "sess-42",
                "X-Trace", "exec-7"
        );

        Map<String, String> merged = ModelHeaders.merge(staticHeaders, dynamicHeaders);
        assertEquals(3, merged.size());
        assertEquals("lingxi", merged.get("X-App"));
        assertEquals("sess-42", merged.get("Command-Session-id"));
        assertFalse(merged.containsKey("command-session-id"));
        assertEquals("exec-7", merged.get("X-Trace"));
        assertThrows(UnsupportedOperationException.class, () -> merged.put("X-New", "1"));
    }

    @Test
    void rejectsReservedHeadersAndIllegalCharacters() {
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Host", "evil.example")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Content-Type", "text/plain")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Content-Length", "10")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Transfer-Encoding", "chunked")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Connection", "close")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("Bad Header", "1")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of("X-Test", "a\r\nb")));
        assertThrows(IllegalArgumentException.class, () -> ModelHeaders.normalize(Map.of(" ", "1")));
    }

    @Test
    void agentRequestAndCompactModelConfigRoundTripHeadersThroughJson() throws Exception {
        AgentRequest request = AgentRequest.builder()
                .executionId("exec-1")
                .requestHeaders(Map.of("Command-Session-id", "sess-1"))
                .compactRequestHeaders(Map.of("Command-Session-id", "compact-sess-1"))
                .build();

        AgentRequest restored = mapper.readValue(mapper.writeValueAsString(request), AgentRequest.class);
        assertEquals(Map.of("Command-Session-id", "sess-1"), restored.requestHeadersOrEmpty());
        assertEquals(Map.of("Command-Session-id", "compact-sess-1"), restored.compactRequestHeadersOrEmpty());

        CompactModelConfig compact = new CompactModelConfig(
                "https://compact.example/v1", "k", "m", true, Map.of("X-Compact", "yes"), "minimal");
        CompactModelConfig restoredCompact = mapper.readValue(mapper.writeValueAsString(compact), CompactModelConfig.class);
        assertEquals(Map.of("X-Compact", "yes"), restoredCompact.headers());
        assertEquals("minimal", restoredCompact.reasoningEffort(), "a stated strength survives the round trip");
    }
}
