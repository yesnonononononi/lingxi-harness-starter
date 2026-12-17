package com.summit.core.conf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.json.ExecutionJson;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Skill roots travel inside execution snapshots, so both shapes have to work: the single
 * {@code path} a previous version stored, and the ordered {@code paths} written today. Snapshots
 * reject unknown properties, so dropping the old key would fail a resume instead of losing Skills.
 */
class SkillConfigJsonTest {

    private final ObjectMapper mapper = ExecutionJson.newObjectMapper();

    @Test
    void singleRootSnapshotLoadsAsAOneElementList() throws Exception {
        SkillConfig config = mapper.readValue("{\"path\":\"D:/skills\"}", SkillConfig.class);

        assertEquals(List.of(Path.of("D:/skills")), config.getPaths());
    }

    @Test
    void rootsSurviveARoundTripInOrderAndTheRetiredKeyIsNotWrittenBack() throws Exception {
        SkillConfig original = new SkillConfig(List.of(Path.of("D:/mine"), Path.of("D:/bundled")));

        String json = mapper.writeValueAsString(original);

        assertEquals(original, mapper.readValue(json, SkillConfig.class));
        assertFalse(mapper.readTree(json).has("path"), json);
    }
}
