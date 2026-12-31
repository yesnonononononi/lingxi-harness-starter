package com.summit.kernel.tools.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.skill.SkillEntryScanner;
import com.summit.core.skill.SkillToolExecutor;
import com.summit.core.tool.KernelTools;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a Skill file on demand. The requested path has to resolve inside one of the configured
 * Skill roots, or inside a Skill directory discovered under one of them, so a Skill document
 * referencing {@code ../../secret} is rejected instead of reading the host's files.
 *
 * <p>The discovered Skill directory is the second allowed boundary, and it exists for mounted
 * Skills: a root may hold an entry reached through a symbolic link or a directory junction, whose
 * real path lies outside the root. That directory is the resource directory this tool reports and
 * the only place such a Skill keeps its referenced files, so accepting it adds nothing beyond the
 * Skill itself — a path outside every Skill directory is still refused.</p>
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

            Path file = locate(pathStr, roots, toolExecution.getSkillConfig().getMaxDepth());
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

    /**
     * The first configured root that resolves the argument to a regular file inside itself or inside
     * a Skill it mounts.
     *
     * <p>The roots are consulted twice on purpose. The O(1) "does it resolve inside this root" test
     * runs over every root before any Skill directory is scanned: a file of a root that sits late in
     * the list (the bundled catalogue, typically) would otherwise walk the whole tree of each root in
     * front of it just to reject it. Only when no root claims the file directly does the mounted-Skill
     * check run, and it keeps the root order.</p>
     */
    private Path locate(String pathStr, List<Path> roots, int maxDepth) throws IOException {
        Path requested = Path.of(pathStr);
        List<Path> resolved = new ArrayList<>(roots.size());
        for (Path root : roots) {
            resolved.add(resolveFile(requested, root));
        }
        for (int index = 0; index < roots.size(); index++) {
            Path file = resolved.get(index);
            if (file != null && file.startsWith(roots.get(index))) return file;
        }
        for (int index = 0; index < roots.size(); index++) {
            Path file = resolved.get(index);
            if (file != null && isInDiscoveredSkillDirectory(file, roots.get(index), maxDepth)) return file;
        }
        return null;
    }

    /** The regular file a root resolves the argument to, or {@code null} when there is none. */
    private static Path resolveFile(Path requested, Path root) throws IOException {
        Path candidate = (requested.isAbsolute() ? requested : root.resolve(requested)).normalize();
        if (!Files.exists(candidate)) return null;
        Path file = candidate.toRealPath();
        return Files.isRegularFile(file) ? file : null;
    }

    /** Whether the path lies in the real directory of a Skill the scan finds below this root. */
    private boolean isInDiscoveredSkillDirectory(Path file, Path root, int maxDepth) {
        for (Path directory : new SkillEntryScanner(maxDepth).skillDirectories(root)) {
            if (file.startsWith(directory)) return true;
        }
        return false;
    }
}
