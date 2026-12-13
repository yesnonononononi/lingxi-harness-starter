package com.summit.core.conf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.json.ExecutionJson;
import com.summit.core.model.ModelProtocol;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompactModelConfigJsonTest {
    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void compactionSelectionSurvivesJsonAndBuilderCopies() throws Exception {
        TextModelConfig config = TextModelConfig.builder().reuseModelForCompaction(true)
                .compactModel(new CompactModelConfig("https://compact.example/v1", "compact-key", "summary"))
                .build();
        TextModelConfig restored = mapper.readValue(mapper.writeValueAsString(config), TextModelConfig.class);
        assertEquals(config, restored);
        assertTrue(restored.isReuseModelForCompaction());
        assertEquals(config.getCompactModel(), restored.toBuilder().protocol(ModelProtocol.OPENAI).build().getCompactModel());
        assertTrue(restored.toBuilder().protocol(ModelProtocol.OPENAI).build().isReuseModelForCompaction());
        assertEquals(config.getCompactModel(), CompactModelConfig.builder()
                .baseUrl("https://compact.example/v1").apiKey("compact-key").modelName("summary").build());
    }

    @Test
    void aSelectionWithoutCompactionStaysOnTheApplicationsModel() throws Exception {
        TextModelConfig plain = mapper.readValue("{}", TextModelConfig.class);
        assertFalse(plain.isReuseModelForCompaction());
        assertNull(plain.getCompactModel());
    }
}
