package com.summit.kernel.tools.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.summit.core.conf.SkillConfig;
import com.summit.core.tool.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ReadSkillToolTest {
    @TempDir Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ReadSkillTool tool = new ReadSkillTool(mapper);

    @Test
    void readsEntryAndReferencedResourceWithoutWorkspace() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path entry = root.resolve("review/SKILL.md");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "Read references/check.md");
        Path reference = entry.getParent().resolve("references/check.md");
        Files.createDirectories(reference.getParent());
        Files.writeString(reference, "check source correctness");

        ToolExecuteResult entryResult = read(List.of(root), entry.toString());
        assertTrue(entryResult.isSuccess());
        assertTrue(entryResult.getToolOutput().contains("Read references/check.md"));
        assertTrue(entryResult.getToolOutput().contains(entry.getParent().toRealPath().toString()));
        ToolExecuteResult referenceResult = read(List.of(root), "review/references/check.md");
        assertTrue(referenceResult.isSuccess());
        assertTrue(referenceResult.getToolOutput().contains("check source correctness"));
    }

    @Test
    void rejectsUnconfiguredRootAndOtherRequestsResources() throws Exception {
        Path first = Files.createDirectories(directory.resolve("first"));
        Path second = Files.createDirectories(directory.resolve("second"));
        Path secret = second.resolve("SKILL.md");
        Files.writeString(secret, "other request content");
        ToolExecuteResult result = read(List.of(first), secret.toString());
        assertFalse(result.isSuccess());
        assertFalse(result.getToolOutput().contains("other request content"));
        assertFalse(read(List.of(first), "../second/SKILL.md").isSuccess());
        assertFalse(read(null, secret.toString()).isSuccess());
    }

    @Test
    void rejectsSymbolicLinksOutsideRoot() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path outside = directory.resolve("outside.md");
        Files.writeString(outside, "outside content");
        Path link = root.resolve("link.md");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException | SecurityException failure) {
            assumeTrue(false, "Symbolic links unavailable: " + failure.getMessage());
        }
        assertFalse(read(List.of(root), link.toString()).isSuccess());
    }

    @Test
    void readsASkillMountedIntoARootThroughALinkWithoutOpeningTheRestOfTheHost() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path library = Files.createDirectories(directory.resolve("library/ego-browser"));
        Files.writeString(library.resolve("SKILL.md"), "ego content");
        Path reference = library.resolve("references/mcp.md");
        Files.createDirectories(reference.getParent());
        Files.writeString(reference, "mcp signature");
        Path siblings = directory.resolve("library/secret.md");
        Files.writeString(siblings, "host secret");
        Path outside = directory.resolve("outside.md");
        Files.writeString(outside, "outside content");
        linkDirectory(root.resolve("ego-browser"), library);

        ToolExecuteResult entry = read(List.of(root), root.resolve("ego-browser/SKILL.md").toString());
        assertTrue(entry.isSuccess(), entry.getToolOutput());
        assertTrue(entry.getToolOutput().contains("ego content"));
        assertTrue(entry.getToolOutput().contains(library.toRealPath().toString()),
                "返回的资源目录是真实目录，正文里的引用就是按它解析的");
        assertTrue(read(List.of(root), reference.toRealPath().toString()).isSuccess(),
                "按资源目录真实路径读引用文件必须放行");
        assertTrue(read(List.of(root), "ego-browser/references/mcp.md").isSuccess());
        assertFalse(read(List.of(root), siblings.toRealPath().toString()).isSuccess(),
                "技能目录之外的宿主机文件不能因为根下有链接就读得到");
        assertFalse(read(List.of(root), outside.toRealPath().toString()).isSuccess());
        assertFalse(read(List.of(root), root.resolve("ego-browser/../../outside.md").toString()).isSuccess(),
                "沿技能目录往上爬到根外仍要拒绝");
    }

    @Test
    void resolvesASkillByNameFromItsDeclaredFrontMatter() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path entry = root.resolve("review-dir/SKILL.md");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "---\nname: \"code-review\"\ndescription: Review source\n---\nReview checklist");

        ToolExecuteResult byName = readByName(List.of(root), "code-review");
        assertTrue(byName.isSuccess(), byName.getToolOutput());
        assertTrue(byName.getToolOutput().contains("Review checklist"));

        assertFalse(readByName(List.of(root), "review-dir").isSuccess(),
                "the directory name is not the published name");
        assertFalse(readByName(List.of(root), "absent").isSuccess());
        assertFalse(tool.execute(ToolExecution.builder().executionId("test")
                .skillConfig(new SkillConfig(List.of(root))).args("{}").build()).isSuccess(),
                "neither a name nor a path is an error");
    }

    @Test
    void malformedArgumentsAndMissingFilesReturnErrors() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        for (String args : List.of("null", "{}", "{", "{\"path\":\"   \"}")) {
            assertFalse(tool.execute(ToolExecution.builder().executionId("test")
                    .skillConfig(new SkillConfig(List.of(root))).args(args).build()).isSuccess());
        }
        assertFalse(read(List.of(root), "absent.md").isSuccess());
        assertFalse(read(List.of(root), ".").isSuccess());
    }

    @Test
    void readsFromAnyConfiguredRootAndStillRejectsEscapes() throws Exception {
        Path user = Files.createDirectories(directory.resolve("user"));
        Path bundled = Files.createDirectories(directory.resolve("bundled"));
        Path entry = bundled.resolve("commit/SKILL.md");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "bundled content");
        Path outside = directory.resolve("outside.md");
        Files.writeString(outside, "outside content");

        assertTrue(read(List.of(user, bundled), entry.toString()).isSuccess());
        assertTrue(read(List.of(user, bundled), "commit/SKILL.md").isSuccess());
        assertFalse(read(List.of(user, bundled), outside.toString()).isSuccess());
        assertFalse(read(List.of(user, bundled), "../outside.md").isSuccess());
    }

    private ToolExecuteResult read(List<Path> roots, String path) throws Exception {
        return tool.execute(ToolExecution.builder().executionId("test")
                .skillConfig(new SkillConfig(roots))
                .args(mapper.writeValueAsString(Map.of("path", path))).build());
    }

    private ToolExecuteResult readByName(List<Path> roots, String name) throws Exception {
        return tool.execute(ToolExecution.builder().executionId("test")
                .skillConfig(new SkillConfig(roots))
                .args(mapper.writeValueAsString(Map.of("name", name))).build());
    }

    /** A directory link: a symbolic link where the platform allows it, a Windows junction otherwise. */
    private static void linkDirectory(Path link, Path target) throws Exception {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertTrue(process.waitFor() == 0, "Directory links unavailable: " + output);
        }
    }
}
