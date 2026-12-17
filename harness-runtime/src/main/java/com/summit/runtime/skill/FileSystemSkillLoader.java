package com.summit.runtime.skill;

import com.summit.core.conf.SkillConfig;
import com.summit.core.skill.SkillLoader;
import com.summit.core.skill.SkillResolver;
import com.summit.core.skill.SkillResume;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * the skill loader for file system.It is valid in the local environment.
 * <p>You <strong>must</strong> manually implement the {@link SkillLoader}</p> if you want to deploy the system in the production environment
 * <p>Every configured root is scanned. The first root declaring a Skill name owns it, later roots
 * only add the names still missing, so precedence is the order of {@link SkillConfig#getPaths()}.
 */
@Slf4j
@RequiredArgsConstructor
public class FileSystemSkillLoader implements SkillLoader {
    private final SkillResolver skillResolver;
    private final String SKILL_MD = "SKILL.md";

    @Override
    public SkillResolver provideSkillResolver() {
        return skillResolver;
    }

    @Override
    public List<SkillResume> load(SkillConfig skillConfig) {
        if(skillResolver == null) {
            throw new IllegalStateException("No SkillResolver available; add CommonMark or provide a custom SkillResolver/SkillLoader");
        }
        List<Path> roots = requireRoots(skillConfig);

        Map<String, SkillResume> byName = new LinkedHashMap<>();
        for (Path root : roots) {
            for (Path entry : findSkillEntries(root)) {
                SkillResume resume = skillResolver.resolve(entry);
                if (resume != null) {
                    byName.putIfAbsent(resume.name(), resume);
                }
            }
        }
        return List.copyOf(byName.values());
    }

    /** The roots to scan: every one of them has to exist, an unusable configuration is an error. */
    private List<Path> requireRoots(SkillConfig skillConfig) {
        List<Path> roots = skillConfig == null ? null : skillConfig.getPaths();
        if (roots == null || roots.isEmpty()) {
            throw new IllegalArgumentException("No Skill root is configured");
        }
        roots.forEach(this::ensurePathIsValid);
        return roots;
    }

    private List<Path> findSkillEntries(Path root) {
        try(Stream<Path> stream = Files.find(root, Integer.MAX_VALUE, (filePath, attrs) -> attrs.isRegularFile()
                && filePath.getFileName().toString().equals(SKILL_MD))){
            return stream.toList();
        }catch (Exception e){
            throw new RuntimeException(e);
        }
    }



    private void ensurePathIsValid(Path path){
        if(path == null)throw new IllegalArgumentException("The path cannot be null");

        if (!Files.exists(path)) {
            throw new IllegalArgumentException("The path " + path + " does not exist");
        }

        if (!Files.isDirectory(path)) {
            throw new IllegalArgumentException("The path " + path + " is not a directory");
        }


    }
}
