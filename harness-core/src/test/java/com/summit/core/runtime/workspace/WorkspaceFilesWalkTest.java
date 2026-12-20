package com.summit.core.runtime.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Listing and traversal stay inside the workspace abstraction; the local backend answers {@code list}.
 */
class WorkspaceFilesWalkTest {

    private final LocalWorkspaceFiles files = new LocalWorkspaceFiles();

    @TempDir
    Path root;

    @Test
    void listReportsDirectoriesWithoutFollowingLinks() throws IOException {
        Files.writeString(root.resolve("a.txt"), "a");
        Files.createDirectories(root.resolve("sub"));

        List<WorkspaceFiles.Entry> entries = files.list(root);

        assertEquals(Set.of("a.txt", "sub"),
                entries.stream().map(entry -> entry.path().getFileName().toString()).collect(Collectors.toSet()));
        assertTrue(entries.stream().filter(entry -> entry.path().getFileName().toString().equals("sub"))
                .allMatch(WorkspaceFiles.Entry::directory));
        assertTrue(entries.stream().filter(entry -> entry.path().getFileName().toString().equals("a.txt"))
                .noneMatch(WorkspaceFiles.Entry::directory));
    }

    @Test
    void walkCollectsNestedFilesAndPrunesRejectedDirectories() throws IOException {
        Files.writeString(root.resolve("top.txt"), "top");
        Files.createDirectories(root.resolve("sub/deep"));
        Files.writeString(root.resolve("sub/deep/nested.txt"), "nested");
        Files.createDirectories(root.resolve("skip"));
        Files.writeString(root.resolve("skip/ignored.txt"), "ignored");

        List<String> names = files.walk(root, path -> path.getFileName().toString().equals("skip"))
                .stream().map(entry -> entry.path().getFileName().toString()).sorted().toList();

        assertEquals(List.of("nested.txt", "top.txt"), names,
                "walk must recurse into kept directories and never enter a rejected one");
    }

    @Test
    void walkWithoutAPrunePredicateSeesEverything() throws IOException {
        Files.createDirectories(root.resolve("sub"));
        Files.writeString(root.resolve("sub/nested.txt"), "nested");

        assertEquals(1, files.walk(root, null).size());
    }

    @Test
    void isDirectoryAnswersTheTypeQuestionFromMetadataAlone() throws IOException {
        Files.writeString(root.resolve("a.txt"), "a");
        Files.createDirectories(root.resolve("sub"));

        assertTrue(files.isDirectory(root.resolve("sub")));
        assertFalse(files.isDirectory(root.resolve("a.txt")), "a file is not a directory");
        assertFalse(files.isDirectory(root.resolve("missing")), "absence is a false answer, not an error");
    }

    @Test
    void unsupportedBackendsMustFailLoudly() {
        WorkspaceFiles unsupported = new WorkspaceFiles() {
            @Override
            public boolean exists(Path path) {
                return false;
            }

            @Override
            public void createDirectories(Path path) {
            }

            @Override
            public void deleteFile(Path path) {
            }

            @Override
            public String readString(Path path, java.nio.charset.Charset charset) {
                return "";
            }

            @Override
            public byte[] readBytes(Path path) {
                return new byte[0];
            }

            @Override
            public boolean isDirectory(Path path) {
                return false;
            }

            @Override
            public void writeString(Path path, String content, java.nio.charset.Charset charset) {
            }
        };

        // An empty list would be indistinguishable from an empty directory.
        assertThrows(UnsupportedOperationException.class, () -> unsupported.list(root));
        assertThrows(UnsupportedOperationException.class, () -> unsupported.walk(root, null));
    }

    @Test
    void readBytesBoundedRespectsExactLimitAndRejectsOversize() throws IOException {
        Path exact = root.resolve("exact.bin");
        byte[] payload = new byte[10_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i & 0x7f);
        }
        Files.write(exact, payload);

        assertArrayEquals(payload, files.readBytes(exact, payload.length).orElseThrow());
        assertTrue(files.readBytes(exact, payload.length - 1).isEmpty());
        assertTrue(files.readBytes(exact, 0).isEmpty());

        Path empty = root.resolve("empty.bin");
        Files.write(empty, new byte[0]);
        assertArrayEquals(new byte[0], files.readBytes(empty, 0).orElseThrow());

        assertThrows(IllegalArgumentException.class, () -> files.readBytes(exact, -1));
        assertThrows(IOException.class, () -> files.readBytes(root.resolve("missing.bin"), 1024));
    }
}
