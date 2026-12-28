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
}
