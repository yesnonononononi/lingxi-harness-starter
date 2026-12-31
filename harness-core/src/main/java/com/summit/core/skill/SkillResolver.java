package com.summit.core.skill;

import java.nio.file.Path;

/**
 * Resolves {@code SKILL.md} and extracts its name and description.
 * <p>The default implementation reads the front matter through {@link SkillFrontMatter}, which is
 * also what addresses a Skill by name afterwards: an application that replaces this resolver
 * replaces the naming the catalog and the reader agree on as well.
 */
public interface SkillResolver {
    SkillResume resolve(Path skillMD);
}
