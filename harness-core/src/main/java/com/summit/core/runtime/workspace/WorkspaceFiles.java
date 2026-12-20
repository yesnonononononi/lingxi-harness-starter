package com.summit.core.runtime.workspace;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Paths are resolved by the owning workspace; implementations preserve its IO boundary. */
public interface WorkspaceFiles {

    /**
     * Returns whether the given path exists. Implementations may throw
     * {@link java.io.UncheckedIOException} when their backend cannot determine
     * existence; execution or transport failure must not be reported as absence.
     */
    boolean exists(Path path);

    /**
     * Returns whether the given path is a directory, without following symbolic links.
     *
     * <p>Answers the type question directly, from one metadata lookup. Callers must not infer it from
     * {@link #list} or {@link #readString} failing: an exception there means the call failed, not that
     * the path is of another type, and the type carried by its message is not part of the contract.</p>
     *
     * <p>A missing path is {@code false}; any other IO failure propagates as {@link IOException},
     * because "the backend could not tell" must not be reported as "it is a file".</p>
     */
    boolean isDirectory(Path path) throws IOException;

    /**
     * Creates the directory and all non-existing parents.
     */
    void createDirectories(Path path) throws IOException;

    /**
     * Deletes the file (not directories) at the given path; no-op when missing.
     */
    void deleteFile(Path path) throws IOException;

    /**
     * Reads the whole file content as a string.
     */
    String readString(Path path, Charset charset) throws IOException;

    /**
     * Reads the whole file content as raw bytes.
     *
     * <p>{@link #readString} decodes with a charset, so it rejects or corrupts payloads that are not
     * text in that charset. Binary callers (images, archives, media) must use this method: the bytes
     * returned are exactly the stored bytes, with no decoding step in between.</p>
     */
    byte[] readBytes(Path path) throws IOException;

    /**
     * Reads the file as raw bytes only when its size does not exceed {@code maxBytes}.
     *
     * <p>Returns {@link Optional#empty()} when the file is larger than {@code maxBytes}, without
     * loading the full payload into heap memory. Implementations should short-circuit on file size
     * and bound the underlying stream read so concurrent growth or special files cannot trigger OOM.</p>
     */
    default Optional<byte[]> readBytes(Path path, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        byte[] bytes = readBytes(path);
        return bytes.length > maxBytes ? Optional.empty() : Optional.of(bytes);
    }

    /**
     * Splits bridge-provided text, preserving blank lines and stripping CR, LF or CRLF terminators.
     */
    default List<String> readLines(Path path, Charset charset) throws IOException {
        return readString(path, charset).lines().toList();
    }

    /**
     * One entry directly under a directory.
     *
     * <p>{@code directory} decides whether {@link #walk} descends into it. Implementations must not
     * follow symbolic links when deciding that flag, so a self-referencing link cannot loop the walk.</p>
     */
    record Entry(Path path, boolean directory) {
    }

    /**
     * Lists the entries directly under the given directory, in the implementation's own order.
     *
     * <p>A backend that cannot enumerate its namespace must throw
     * {@link UnsupportedOperationException} instead of returning an empty list: callers cannot tell an
     * unsupported workspace from an empty directory, and would report "no matches" for a full one.</p>
     *
     * <p>Implementations must reject a non-directory path with
     * {@link java.nio.file.NotDirectoryException}, the type {@code java.nio.file.Files.list} raises,
     * so no caller has to match on a message string.</p>
     */
    default List<Entry> list(Path directory) throws IOException {
        throw new UnsupportedOperationException(
                "Listing is not supported by this workspace files implementation");
    }

    /**
     * Collects the regular files under {@code root} at any depth, {@code root} itself excluded.
     *
     * <p>Directories for which {@code directoryToSkip} returns {@code true} are never entered, which is
     * how callers prune vendor and build output without reading it. Derived from {@link #list} on
     * purpose: traversal stays the single listing rule, so a backend only answers one question about
     * its own namespace.</p>
     */
    default List<Entry> walk(Path root, Predicate<Path> directoryToSkip) throws IOException {
        List<Entry> files = new ArrayList<>();
        Deque<Path> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            for (Entry entry : list(pending.pop())) {
                if (!entry.directory()) {
                    files.add(entry);
                } else if (directoryToSkip == null || !directoryToSkip.test(entry.path())) {
                    pending.push(entry.path());
                }
            }
        }
        return files;
    }

    /**
     * Writes (or fully replaces) the file content. Creates the file when missing.
     */
    void writeString(Path path, String content, Charset charset) throws IOException;

}
