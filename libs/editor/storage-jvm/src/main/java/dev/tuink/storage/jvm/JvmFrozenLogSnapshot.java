package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentSizeLimitException;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.FrozenLogSnapshot;
import java.io.IOException;
import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** One copied finite prefix; successful preparation transfers the same private backing to the document. */
final class JvmFrozenLogSnapshot implements FrozenLogSnapshot {
    private final DocumentResource resource;
    private final Path original;
    private final long generation, bytes;
    private final String fingerprint;
    private final MessageDigest fingerprintState;
    private final Object fileKey;
    private final java.util.function.Consumer<DocumentOpenMode> decoding;
    private final Lease lease;
    private final Cleaner.Cleanable cleanable;
    private final AtomicBoolean consumed = new AtomicBoolean(), closed = new AtomicBoolean();
    private volatile StorageOperation preparing;

    private JvmFrozenLogSnapshot(DocumentResource resource, Path original, long generation, long bytes,
        String fingerprint, MessageDigest fingerprintState, Object fileKey, PagedFileText.Cleanup backing,
        java.util.function.Consumer<DocumentOpenMode> decoding) {
        this.resource = resource;
        this.original = original;
        this.generation = generation;
        this.bytes = bytes;
        this.fingerprint = fingerprint;
        this.fingerprintState = fingerprintState;
        this.fileKey = fileKey;
        this.decoding = decoding;
        lease = new Lease(backing);
        cleanable = PagedFileText.registerCleanup(this, lease);
    }

    static FrozenLogSnapshot capture(DocumentResource resource, Path original, long generation, long bytes,
        FileChannel input, BasicFileAttributes identity, StorageOperation operation, Path cacheDirectory) throws IOException {
        return capture(resource, original, generation, bytes, input, identity, operation, cacheDirectory, null);
    }

    static FrozenLogSnapshot capture(DocumentResource resource, Path original, long generation, long bytes,
        FileChannel input, BasicFileAttributes identity, StorageOperation operation, Path cacheDirectory,
        java.util.function.Consumer<DocumentOpenMode> decoding) throws IOException {
        operation.checkCancelled();
        if (bytes > PagedFileText.MAXIMUM_BYTES) throw new DocumentSizeLimitException(PagedFileText.MAXIMUM_BYTES, generation);
        PagedFileText.Cleanup backing = PagedFileText.createBacking(cacheDirectory);
        boolean accepted = false;
        try {
            MessageDigest digest = digest();
            byte[] buffer = new byte[64 * 1024];
            byte[] first = JvmLogTailReader.read(input, 0, (int) Math.min(64, bytes), operation);
            byte[] last = JvmLogTailReader.read(input, Math.max(0, bytes - 64), (int) Math.min(64, bytes), operation);
            long position = 0;
            while (position < bytes) {
                operation.checkCancelled();
                int requested = (int) Math.min(buffer.length, bytes - position);
                ByteBuffer chunk = ByteBuffer.wrap(buffer, 0, requested);
                int count = input.read(chunk, position);
                if (count < 0) throw new IOException("Log was truncated while freezing its finite prefix");
                digest.update(buffer, 0, count);
                chunk.flip();
                while (chunk.hasRemaining()) backing.channel.write(chunk);
                position += count;
                operation.progress(StorageOperation.Phase.STAGING, position, bytes);
            }
            if (input.size() < bytes
                || !Arrays.equals(first, JvmLogTailReader.read(input, 0, first.length, operation))
                || !Arrays.equals(last, JvmLogTailReader.read(input, Math.max(0, bytes - 64), last.length, operation))) {
                throw new IOException("Log changed while freezing its finite prefix");
            }
            BasicFileAttributes current = Files.readAttributes(original, BasicFileAttributes.class);
            if (identity.fileKey() != null && current.fileKey() != null && !identity.fileKey().equals(current.fileKey()))
                throw new IOException("Log rotated while freezing its finite prefix");
            if (current.size() == identity.size() && !current.lastModifiedTime().equals(identity.lastModifiedTime()))
                throw new IOException("Log was rewritten while freezing its finite prefix");
            operation.checkCancelled();
            MessageDigest retained = PagedFileText.copyDigest(digest);
            var captured = new JvmFrozenLogSnapshot(resource, original, generation, bytes,
                HexFormat.of().formatHex(digest.digest()), retained, identity.fileKey(), backing, decoding);
            accepted = true;
            return captured;
        } finally { if (!accepted) backing.run(); }
    }

    @Override public DocumentResource resource() { return resource; }
    @Override public long generation() { return generation; }
    @Override public long byteCount() { return bytes; }

    @Override public DocumentLoad prepare(DocumentOpenMode mode, DocumentOpenContext context) throws IOException {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(context, "context");
        context.operation().checkCancelled();
        if (closed.get()) throw new IOException("Log capture is closed");
        if (!consumed.compareAndSet(false, true)) throw new IllegalStateException("Log capture was already prepared");
        preparing = context.operation();
        PagedFileText.Cleanup backing = lease.take();
        boolean transferred = false;
        try {
            if (closed.get()) throw new IOException("Log capture is closed");
            context.generation(generation);
            DocumentPreviewReader.capture(backing.path, mode, context);
            transferred = true;
            DocumentLoad loaded = PagedFileText.adoptFrozen(resource, original, mode, bytes, context,
                backing, fingerprint, new PagedFileText.LogOrigin(generation, original, fileKey, fingerprintState), decoding);
            try {
                context.operation().checkCancelled();
                if (closed.get()) throw new IOException("Log capture was cancelled");
                return loaded;
            } catch (IOException | RuntimeException | Error failure) {
                // A preview consumer may already hold this immutable source independently.
                if (!context.previewEnabled()) ((PagedFileText) loaded.source()).discardUnpublished();
                throw failure;
            }
        } finally {
            preparing = null;
            if (!transferred) backing.run();
            cleanable.clean();
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        StorageOperation operation = preparing;
        if (operation != null) operation.requestCancellation();
        cleanable.clean();
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new AssertionError(unavailable); }
    }
    private static final class Lease implements Runnable {
        private PagedFileText.Cleanup backing;
        private Lease(PagedFileText.Cleanup backing) { this.backing = backing; }
        synchronized PagedFileText.Cleanup take() throws IOException {
            if (backing == null) throw new IOException("Log capture has been released");
            PagedFileText.Cleanup owned = backing;
            backing = null;
            return owned;
        }
        @Override public synchronized void run() {
            if (backing != null) { backing.run(); backing = null; }
        }
    }
}
