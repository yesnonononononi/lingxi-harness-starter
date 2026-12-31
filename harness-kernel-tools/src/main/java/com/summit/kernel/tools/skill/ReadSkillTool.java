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

import java.io.BufferedReader;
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
 *
 * <p>An entry is addressed either by path or by the name the catalog published for it: the catalog
 * prints names only, and the name is what the Skill declares in its own front matter, so a lookup
 * by name scans the same roots the catalog was built from instead of guessing a directory layout.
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
            String name = argument.getName();

            boolean hasPath = pathStr != null && !pathStr.isBlank();
            if (!hasPath && (name == null || name.isBlank())) {
                return ToolExecuteResult.err("Either a Skill name or a path is required");
            }

            if (toolExecution.getSkillConfig() == null || toolExecution.getSkillConfig().getPaths() == null
                    || toolExecution.getSkillConfig().getPaths().isEmpty()) {
                return ToolExecuteResult.err("No Skill directory configured for this request");
            }

            List<Path> roots = existingRoots(toolExecution.getSkillConfig().getPaths());
            if (roots.isEmpty()) return ToolExecuteResult.err("Skill root is not a directory");

            int maxDepth = toolExecution.getSkillConfig().getMaxDepth();
            Path file = hasPath
                    ? locate(pathStr, roots, maxDepth)
                    : locateByName(name.strip(), roots, maxDepth);
            if (file == null) {
                return ToolExecuteResult.err(hasPath
                        ? "Path is outside the configured Skill directories or not a file"
                        : "No Skill named " + name.strip() + " is declared under the configured Skill directories");
            }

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

    /**
     * The entry of the Skill the catalog published under {@code name}, or {@code null} when no root
     * declares it.
     *
     * <p>The catalog prints the name a Skill declares in the front matter of its {@code SKILL.md},
     * so the lookup matches exactly that and never the directory the entry happens to sit in. Roots
     * are consulted in the order the catalog was built from, which is the precedence the model was
     * shown.</p>
     */
    private Path locateByName(String name, List<Path> roots, int maxDepth) throws IOException {
        SkillEntryScanner scanner = new SkillEntryScanner(maxDepth);
        for (Path root : roots) {
            for (Path entry : scanner.findEntries(root)) {
                if (name.equals(declaredName(entry))) {
                    return entry.toRealPath();
                }
            }
        }
        return null;
    }

    /** The name a Skill declares in the front matter of its {@code SKILL.md}, or {@code null} when it declares none. */
    private static String declaredName(Path entry) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(entry)) {
            String first = reader.readLine();
            if (first == null || !"---".equals(first.strip())) {
                return null;
            }
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if ("---".equals(line.strip())) {
                    return null;
                }
                if (line.startsWith("name:")) {
                    return unquote(line.substring("name:".length()).strip());
                }
            }
        }
        return null;
    }

    /** A front-matter scalar without its surrounding quotes: YAML quotes it, the catalog prints it bare. */
    private static String unquote(String value) {
        boolean quoted = value.length() >= 2
                && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"));
        return quoted ? value.substring(1, value.length() - 1) : value;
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
