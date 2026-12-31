package com.summit.core.skill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillEntryScannerTest {

    @TempDir
    Path directory;

    @Test
    void findsOnlyEntriesNamedSkillMdThatAreRegularFiles() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Files.writeString(root.resolve("notes.txt"), "not a skill");
        Path entry = root.resolve("review/SKILL.md");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "# review");
        Files.createDirectories(root.resolve("not-an-entry/SKILL.md"));

        assertEquals(List.of(entry), new SkillEntryScanner(8).findEntries(root));
    }

    @Test
    void ordersEntriesByPathSoTheCatalogRendersTheSameWay() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path later = writeEntry(root.resolve("zeta/SKILL.md"));
        Path earlier = writeEntry(root.resolve("alpha/SKILL.md"));

        assertEquals(List.of(earlier, later), new SkillEntryScanner(8).findEntries(root));
    }

    @Test
    void stopsAtTheConfiguredDepth() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path shallow = writeEntry(root.resolve("one/SKILL.md"));
        Path deep = writeEntry(root.resolve("one/nested/deep/SKILL.md"));

        assertEquals(List.of(shallow), new SkillEntryScanner(2).findEntries(root));
        assertEquals(List.of(shallow, deep), new SkillEntryScanner(4).findEntries(root));
    }

    @Test
    void rejectsADepthThatCouldNotVisitAnything() {
        assertThrows(IllegalArgumentException.class, () -> new SkillEntryScanner(0));
        assertThrows(IllegalArgumentException.class, () -> new SkillEntryScanner(-1));
        assertEquals(List.of(), new SkillEntryScanner(1).findEntries(directory));
    }

    @Test
    void followsALinkedDirectoryAndKeepsTheWalkedPath() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path library = writeDirectory(directory.resolve("library/ego-browser"));
        Path link = root.resolve("ego-browser");
        linkDirectory(link, library);

        assertEquals(List.of(link.resolve("SKILL.md")), new SkillEntryScanner(8).findEntries(root),
                "入口路径必须还是根下的链接路径，模型才照着提示词读得到");
        assertEquals(List.of(library.toRealPath()), new SkillEntryScanner(8).skillDirectories(root),
                "读取边界取的是技能目录的真实路径");
    }

    @Test
    void scansADirectoryReachedThroughTwoLinksOnce() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path library = writeDirectory(directory.resolve("library/shared"));
        linkDirectory(root.resolve("first"), library);
        linkDirectory(root.resolve("second"), library);

        List<Path> entries = new SkillEntryScanner(8).findEntries(root);

        assertEquals(1, entries.size(), "同一真实目录只扫一次，技能不会重名两次");
        assertEquals("SKILL.md", entries.getFirst().getFileName().toString());
    }

    @Test
    void endsALinkBackToAnAncestorAndStillFindsTheOtherSkills() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path entry = writeEntry(root.resolve("review/SKILL.md"));
        linkDirectory(root.resolve("loop"), root);

        assertEquals(List.of(entry), new SkillEntryScanner(8).findEntries(root));
    }

    @Test
    void skipsADeadLinkWithoutHidingItsSiblings() throws Exception {
        Path root = Files.createDirectories(directory.resolve("skills"));
        Path entry = writeEntry(root.resolve("review/SKILL.md"));
        danglingLink(root.resolve("dead"), directory.resolve("vanished"));

        assertEquals(List.of(entry), new SkillEntryScanner(8).findEntries(root));
    }

    @Test
    void aMissingRootScansToNothingInsteadOfCreatingIt() {
        Path absent = directory.resolve("absent");

        assertEquals(List.of(), new SkillEntryScanner(8).findEntries(absent));
        assertFalse(Files.exists(absent), "扫描不得顺手把根建出来");
    }

    private static Path writeEntry(Path entry) throws IOException {
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "# " + entry.getParent().getFileName());
        return entry;
    }

    private static Path writeDirectory(Path skillDirectory) throws IOException {
        writeEntry(skillDirectory.resolve("SKILL.md"));
        return skillDirectory;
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

    private void danglingLink(Path link, Path target) throws Exception {
        Files.createDirectories(target);
        linkDirectory(link, target);
        Files.delete(target);
    }
}
