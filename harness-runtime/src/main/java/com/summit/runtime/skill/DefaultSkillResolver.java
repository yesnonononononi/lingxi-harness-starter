package com.summit.runtime.skill;

import com.summit.core.skill.SkillFrontMatter;
import com.summit.core.skill.SkillResolver;
import com.summit.core.skill.SkillResume;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads a {@code SKILL.md} and answers with the name and summary its front matter declares.
 *
 * <p>The header is read by {@link SkillFrontMatter}, the same parser {@code read_skill} uses to
 * look a Skill up by name: the catalog can only offer the names this resolver found, so the two
 * have to agree on where a name sits in the file.</p>
 */
@Slf4j
public class DefaultSkillResolver implements SkillResolver {

    @Override
    public SkillResume resolve(Path skillMD) {
        String fileContent;
        try {
            fileContent = Files.readString(skillMD);
        } catch (IOException e) {
            log.error("Error reading file: {}", skillMD, e);
            throw new RuntimeException(e);
        }
        if (fileContent.isEmpty()) {
            return null;
        }
        SkillFrontMatter.Fields fields = SkillFrontMatter.parse(fileContent);
        if (fields.name() == null || fields.name().isEmpty()) {
            return null;
        }
        return new SkillResume(fields.name(), fields.description(), skillMD.toAbsolutePath().toString());
    }
}
