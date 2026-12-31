package com.summit.core.skill;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Enumerates {@code SKILL.md} entries under one Skill root, walking it with
 * {@link FileVisitOption#FOLLOW_LINKS} so a Skill mounted through a symbolic link or a directory
 * junction is discovered like any other one.
 *
 * <p>This is the one traversal the framework uses: the loader builds its catalog from
 * {@link #findEntries(Path)} and the reader takes its containment boundary from
 * {@link #skillDirectories(Path)}. Two walks would drift apart, and a depth honoured by one but
 * not the other would turn a catalog entry into one the reader rejects.</p>
 *
 * <p>Three situations are contained instead of propagated — a link cycle, a link that no longer
 * resolves and a directory already scanned through another path — so one broken link can neither
 * hide the other Skills of the root nor make the walk run away. The entries keep the path they
 * were walked at, so an entry mounted into a root still reads as a path below that root.</p>
 */
@Slf4j
public class SkillEntryScanner {

    /** The file naming a Skill entry. */
    public static final String SKILL_FILE = "SKILL.md";

    /** Levels below the root to walk, counted the way {@link Files#walkFileTree} counts them. */
    private final int maxDepth;

    public SkillEntryScanner(int maxDepth) {
        if (maxDepth < 1) {
            throw new IllegalArgumentException("Skill scan depth must be at least 1: " + maxDepth);
        }
        this.maxDepth = maxDepth;
    }

    /** Every {@code SKILL.md} below the root, ordered by path so the catalog renders the same way. */
    public List<Path> findEntries(Path root) {
        List<Path> entries = new ArrayList<>();
        try {
            Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), maxDepth, new EntryVisitor(entries));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to scan Skill root " + root, e);
        }
        entries.sort(Comparator.comparing(Path::toString));
        return entries;
    }

    /**
     * Real paths of the directories holding a discovered entry. A Skill reached through a link lives
     * outside its root's real path, yet its own directory is where its referenced files are — this
     * is the boundary that keeps such a Skill readable without letting anything else through.
     */
    public List<Path> skillDirectories(Path root) {
        Set<Path> directories = new LinkedHashSet<>();
        for (Path entry : findEntries(root)) {
            try {
                directories.add(entry.getParent().toRealPath());
            } catch (IOException e) {
                log.warn("Skipping Skill directory that no longer resolves: entry={}, reason={}", entry, e.toString());
            }
        }
        return List.copyOf(directories);
    }

    private final class EntryVisitor extends SimpleFileVisitor<Path> {
        private final List<Path> entries;
        /** Real directories already scanned, so a cycle ends and two links to one directory are read once. */
        private final Set<Path> scanned = new HashSet<>();

        private EntryVisitor(List<Path> entries) {
            this.entries = entries;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            Path real;
            try {
                real = dir.toRealPath();
            } catch (IOException e) {
                log.warn("Skipping unreadable Skill directory: path={}, reason={}", dir, e.toString());
                return FileVisitResult.SKIP_SUBTREE;
            }
            if (!scanned.add(real)) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            if (attrs.isRegularFile() && SKILL_FILE.equals(file.getFileName().toString())) {
                entries.add(file);
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exception) {
            log.warn("Skipping Skill path that cannot be visited: path={}, reason={}", file, exception.toString());
            return FileVisitResult.CONTINUE;
        }
    }
}
