package dev.tuink.project.git.jvm;

import dev.tuink.files.jvm.FileAccessAttributes;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;

/** One native-compatible config transaction, bound to the resolved file rather than a symbolic alias. */
final class GitConfigFile implements AutoCloseable {
    private static final int MAX_BYTES = 1024 * 1024;
    @FunctionalInterface interface Validation { void run() throws IOException, InterruptedException; }

    private final Path requested, file, lock;
    private final FileChannel channel;
    private final Object lockKey, originalKey;
    private final byte[] original;
    private final FileAccessAttributes access;
    private Path temporary;
    final Path candidate;
    private boolean published;

    GitConfigFile(Path requested) throws IOException {
        this.requested = requested.toAbsolutePath();
        file = resolve(this.requested);
        lock = file.resolveSibling(file.getFileName() + ".lock");
        // Reserve the entry before opening its channel. Some providers publish a
        // newly opened channel's entry only on close; a native lock must be visible immediately.
        if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix"))
            Files.createFile(lock, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(lock);
        Object acquiredKey = null;
        FileChannel opened = null;
        try {
            acquiredKey = key(lock); lockKey = acquiredKey;
            opened = FileChannel.open(lock, StandardOpenOption.WRITE); channel = opened;
            if (!Objects.equals(lockKey, key(lock))) throw GitReadContext.changed("Git config lock changed while opening");
            if (!file.equals(resolve(this.requested))) throw GitReadContext.changed("Git config binding changed before locking");
            original = read(file);
            originalKey = original == null ? null : key(file);
            access = original == null ? null : FileAccessAttributes.read(file);
            temporary = Files.createTempDirectory(file.getParent(), "tuink-config-");
            candidate = temporary.resolve("config");
            Files.write(candidate, original == null ? new byte[0] : original);
            requireCurrent();
        } catch (IOException | RuntimeException | Error failure) {
            try {
                if (opened != null) opened.close();
                if (Objects.equals(acquiredKey, keyIfPresent(lock))) Files.deleteIfExists(lock);
                cleanup();
            } catch (IOException secondary) { failure.addSuppressed(secondary); }
            throw failure;
        }
    }

    static Path resolve(Path requested) throws IOException {
        // Resolve symbolic directory components before interpreting '..', as native Git does.
        Path path = requested.toAbsolutePath();
        var missing = new ArrayDeque<Path>();
        while (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            missing.addFirst(path.getFileName()); path = path.getParent();
        }
        path = path.toRealPath();
        for (Path name : missing) path = path.resolve(name);
        return path;
    }

    static byte[] read(Path file) throws IOException {
        try {
            Object before = key(file);
            // The target is already resolved. Verify that it remains the same ordinary
            // entry around the read, including on providers without NOFOLLOW stream options.
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new GitProcess.Failure(
                    dev.tuink.project.git.RepositoryService.Problem.OUTPUT_LIMIT, "Git config exceeds 1 MiB");
                if (!Objects.equals(before, key(file))) throw GitReadContext.changed("Git config changed while reading");
                return bytes;
            }
        } catch (NoSuchFileException missing) { return null; }
    }

    void requireCurrent() throws IOException {
        if (!file.equals(resolve(requested)) || !Objects.equals(lockKey, keyIfPresent(lock))
            || !Objects.equals(originalKey, keyIfPresent(file)) || !Arrays.equals(original, read(file))
            || access != null && !access.equals(FileAccessAttributes.read(file)))
            throw GitReadContext.changed("Git config, its symbolic binding or access policy changed; reload before applying");
    }

    void publish(Validation validate) throws IOException, InterruptedException {
        byte[] bytes = read(candidate);
        if (bytes == null) throw GitReadContext.changed("Prepared Git config disappeared");
        var buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.force(true);
        if (access != null) access.apply(lock);
        validate.run();
        requireCurrent();
        channel.close();
        Files.move(lock, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        published = true;
    }

    private static Object key(Path file) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw GitReadContext.changed("Git config requires an ordinary file");
        return attributes.fileKey();
    }
    private static Object keyIfPresent(Path file) throws IOException {
        try { return key(file); } catch (NoSuchFileException missing) { return null; }
    }
    private void cleanup() throws IOException {
        if (temporary == null) return;
        Files.deleteIfExists(temporary.resolve("config.lock"));
        Files.deleteIfExists(temporary.resolve("config"));
        Files.deleteIfExists(temporary);
    }
    @Override public void close() throws IOException {
        try { channel.close(); }
        finally {
            try { if (!published && Objects.equals(lockKey, keyIfPresent(lock))) Files.deleteIfExists(lock); }
            finally { cleanup(); }
        }
    }
}
