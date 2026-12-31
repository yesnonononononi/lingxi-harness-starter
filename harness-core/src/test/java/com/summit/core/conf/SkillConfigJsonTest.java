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

    @Test
    void aSnapshotWithoutADepthScansWithTheDefaultDepth() throws Exception {
        SkillConfig config = mapper.readValue("{\"paths\":[\"D:/skills\"]}", SkillConfig.class);

        assertEquals(SkillConfig.DEFAULT_MAX_DEPTH, config.getMaxDepth());
        assertEquals(8, config.getMaxDepth(), "默认深度是 8 层，写死在快照里就不用业务每次补");
    }

    @Test
    void aConfiguredDepthSurvivesARoundTrip() throws Exception {
        SkillConfig original = new SkillConfig(List.of(Path.of("D:/skills")), 3);

        assertEquals(original, mapper.readValue(mapper.writeValueAsString(original), SkillConfig.class));
    }
}
