package com.summit.core.conf;

import com.fasterxml.jackson.annotation.JsonSetter;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.util.List;

/**
 * Host-side Skill roots used by the default filesystem implementations, in precedence order.
 *
 * <p>The first root that declares a Skill name owns it and later roots only fill the names the
 * earlier ones do not have. That lets an application ship a bundled catalogue while the user's
 * own directory still overrides single entries without forking the whole catalogue.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class SkillConfig {

    /** Directories scanned recursively for {@code SKILL.md}, most significant first. */
    private List<Path> paths;

    /**
     * Reads a snapshot written when only one root could be configured: {@code {"path":"..."}}
     * becomes a one-root list. Snapshots reject unknown properties, so without this an execution
     * restored from such a checkpoint would fail to deserialize instead of keeping its Skills.
     */
    @JsonSetter("path")
    void readSingleRoot(Path path) {
        this.paths = path == null ? null : List.of(path);
    }
}
