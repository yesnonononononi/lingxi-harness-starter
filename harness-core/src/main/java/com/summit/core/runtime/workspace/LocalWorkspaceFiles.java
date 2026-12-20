package com.summit.core.runtime.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public final class LocalWorkspaceFiles implements WorkspaceFiles {
    private static final int BOUNDED_READ_BUFFER_SIZE = 8192;

    @Override
    public boolean exists(Path path) {
        return Files.exists(path);
    }

    @Override
    public boolean isDirectory(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isDirectory();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    @Override
    public void createDirectories(Path path) throws IOException {
        Files.createDirectories(path);
    }

    @Override
    public void deleteFile(Path path) throws IOException {
        Files.deleteIfExists(path);
    }

    @Override
    public String readString(Path path, Charset charset) throws IOException {
        return Files.readString(path, charset);
    }

    @Override
    public byte[] readBytes(Path path) throws IOException {
        return Files.readAllBytes(path);
    }

    @Override
    public Optional<byte[]> readBytes(Path path, int maxBytes) throws IOException {
        return readBounded(path, maxBytes);
    }

    /**
     * Reads at most {@code maxBytes} bytes from {@code path} without ever buffering an oversized file
     * into the heap. Returns {@link Optional#empty()} if the file exceeds {@code maxBytes}.
     */
    public static Optional<byte[]> readBounded(Path path, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be >= 0: " + maxBytes);
        }
        // Fast-path: skip opening the stream when the filesystem already reports a regular file
        // larger than maxBytes. Still enforce the byte ceiling during streaming to guard against
        // concurrent growth (TOCTOU) and special files reporting size 0.
        if (Files.isRegularFile(path) && Files.size(path) > maxBytes) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(path)) {
            int initialCapacity = Math.min(maxBytes, BOUNDED_READ_BUFFER_SIZE);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(initialCapacity, 0));
            byte[] buffer = new byte[BOUNDED_READ_BUFFER_SIZE];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    return Optional.empty();
                }
                out.write(buffer, 0, read);
            }
            return Optional.of(out.toByteArray());
        }
    }

    @Override
    public List<Entry> list(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            // NOFOLLOW_LINKS: a link is reported as a file, so walk never descends through one.
            return entries.map(path -> new Entry(path, Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)))
                    .toList();
        }
    }

    @Override
    public void writeString(Path path, String content, Charset charset) throws IOException {
        Files.writeString(path, content, charset);
    }

}
