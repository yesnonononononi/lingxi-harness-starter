package com.summit.core.conf;

import com.fasterxml.jackson.annotation.JsonSetter;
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
@NoArgsConstructor
public class SkillConfig {

    /** Levels below a root to scan for {@code SKILL.md} unless the request states another depth. */
    public static final int DEFAULT_MAX_DEPTH = 8;

    /** Directories scanned recursively for {@code SKILL.md}, most significant first. */
    private List<Path> paths;

    /**
     * Levels below each root the scan may descend, counted from the root as level 0. The bound is
     * what keeps a host directory holding an unrelated deep tree — or a mounted Skill library — from
     * turning one request into an unbounded walk. It bounds discovery only: a file inside an already
     * discovered Skill directory stays readable at any depth.
     */
    private int maxDepth = DEFAULT_MAX_DEPTH;

    public SkillConfig(List<Path> paths) {
        this(paths, DEFAULT_MAX_DEPTH);
    }

    public SkillConfig(List<Path> paths, int maxDepth) {
        this.paths = paths;
        this.maxDepth = maxDepth;
    }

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
