package com.summit.kernel.tools.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.skill.SkillToolExecutor;
import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import com.summit.core.tool.ToolExecutor;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a Skill file on demand. The requested path has to resolve inside one of the configured
 * Skill roots, so a Skill document referencing {@code ../../secret} is rejected instead of
 * reading the host's files.
 */
@RequiredArgsConstructor
@Slf4j
public class ReadSkillTool implements SkillToolExecutor {
    public static final String NAME = KernelTools.READ_SKILL;
    private final ObjectMapper objectMapper;

    @Override
    public boolean requiresWorkspace() {
        return false;
    }
    @Override
    public @NonNull ToolExecuteResult execute(ToolExecution toolExecution) {
        try {
            String args = toolExecution.getArgs();
            ReadSkillToolArgument argument = objectMapper.readValue(args, ReadSkillToolArgument.class);
            if (argument == null) return ToolExecuteResult.err("Skill arguments must be an object");

            String pathStr = argument.getPath();

            if(pathStr == null || pathStr.isBlank())return ToolExecuteResult.err("Path is null or empty");

            if (toolExecution.getSkillConfig() == null || toolExecution.getSkillConfig().getPaths() == null
                    || toolExecution.getSkillConfig().getPaths().isEmpty()) {
                return ToolExecuteResult.err("No Skill directory configured for this request");
            }

            List<Path> roots = existingRoots(toolExecution.getSkillConfig().getPaths());
            if (roots.isEmpty()) return ToolExecuteResult.err("Skill root is not a directory");

            Path file = locate(pathStr, roots);
            if (file == null) return ToolExecuteResult.err("Path is outside the configured Skill directories or not a file");

            String content = Files.readString(file);

            return ToolExecuteResult.success(String.format("""
                    name: %s
                    path: %s
                    resourceDirectory: %s
                    content:
                    %s
                    """,argument.getName() == null ? file.getFileName() : argument.getName(),
                    file, file.getParent(), content));

        }catch (Exception e){
            return ToolExecuteResult.err("Failed to read skill:"+e.getMessage());
        }
    }

    /** Real paths of the configured roots that still exist as directories. */
    private List<Path> existingRoots(List<Path> configured) throws Exception {
        List<Path> roots = new ArrayList<>();
        for (Path root : configured) {
            if (Files.isDirectory(root)) {
                roots.add(root.toRealPath());
            }
        }
        return roots;
    }

    /** The first configured root that resolves the argument to a regular file inside itself. */
    private Path locate(String pathStr, List<Path> roots) throws Exception {
        Path requested = Path.of(pathStr);
        for (Path root : roots) {
            Path candidate = (requested.isAbsolute() ? requested : root.resolve(requested)).normalize();
            if (!Files.exists(candidate)) continue;
            Path file = candidate.toRealPath();
            if (file.startsWith(root) && Files.isRegularFile(file)) return file;
        }
        return null;
    }
}
