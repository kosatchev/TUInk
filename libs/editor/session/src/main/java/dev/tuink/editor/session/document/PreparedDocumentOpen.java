package dev.tuink.editor.session.document;

import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.log.LogDocumentStorage;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import dev.tuink.editor.storage.log.LogTailReader;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One detached read followed by owner admission. The host resolves workspace
 * aliases and creates a document only after accepting the matching read result.
 * Cancelling an open never publishes a document. Providers may stop at cooperative chunk boundaries;
 * cancellation never interrupts a worker thread or admits a late read result.
 */
public final class PreparedDocumentOpen {
    private static final int CAPTURED = 0;
    private static final int READING = 1;
    private static final int READY = 2;
    private static final int ACCEPTED = 3;
    private static final int FAILED = 4;
    private static final int CANCELLED = 5;

    private final Thread owner = Thread.currentThread();
    private final DocumentResource resource;
    private final DocumentOpenMode mode;
    private final boolean allowMissing;
    private final AtomicInteger state = new AtomicInteger(CAPTURED);
    private final StorageOperation operation = new StorageOperation(StorageOperation.Phase.STAGING);
    private final DocumentOpenContext context;
    private volatile DocumentLoad observed;
    private final long autoLogThresholdBytes;
    private final boolean forceLog;
    private volatile LogOpening logOpening;
    private final AtomicBoolean logClaimed = new AtomicBoolean();
    private volatile long logBaseGeneration = -1, logBaseBytes = -1;

    /** A detached reader lease; the host claims it once and closes it on its I/O worker. */
    public record LogOpening(LogTailReader reader, LogFrame firstFrame) {
        public LogOpening { Objects.requireNonNull(reader); Objects.requireNonNull(firstFrame); }
    }

    public PreparedDocumentOpen(DocumentResource resource, DocumentOpenMode mode, boolean allowMissing) {
        this(resource, mode, allowMissing, ResourceMode.AUTO);
    }

    public PreparedDocumentOpen(DocumentResource resource, DocumentOpenMode mode, boolean allowMissing,
        ResourceMode resourceMode) {
        this(resource, mode, allowMissing, resourceMode, 0);
    }

    public PreparedDocumentOpen(DocumentResource resource, DocumentOpenMode mode, boolean allowMissing,
        ResourceMode resourceMode, long autoLogThresholdBytes) {
        this(resource, mode, allowMissing, resourceMode, autoLogThresholdBytes, false);
    }

    /** Explicit Log requests bypass automatic size admission when the provider supports live logs. */
    public PreparedDocumentOpen(DocumentResource resource, DocumentOpenMode mode, boolean allowMissing,
        ResourceMode resourceMode, long autoLogThresholdBytes, boolean forceLog) {
        if (autoLogThresholdBytes < 0) throw new IllegalArgumentException("Negative automatic log threshold");
        this.resource = Objects.requireNonNull(resource, "resource");
        this.mode = Objects.requireNonNull(mode, "mode");
        this.allowMissing = allowMissing;
        this.context = new DocumentOpenContext(resourceMode, operation, true);
        this.autoLogThresholdBytes = autoLogThresholdBytes;
        this.forceLog = forceLog;
    }

    public DocumentResource resource() { return resource; }
    public DocumentOpenMode mode() { return mode; }
    public boolean allowMissing() { return allowMissing; }
    public ResourceMode resourceMode() { return context.resourceMode(); }
    public DocumentOpenPreview preview() {
        return state.get() == CANCELLED || state.get() == FAILED ? null : context.preview();
    }
    public dev.tuink.editor.storage.DocumentReadyRange readyRange() { return context.readyRange(); }
    public StorageOperation operation() { return operation; }
    public StorageOperation.Progress progress() { return operation.snapshot(); }
    public LogOpening claimLogOpening() {
        requireOwner();
        LogOpening value = logOpening;
        return value != null && !cancelled() && logClaimed.compareAndSet(false, true) ? value : null;
    }
    public long logBaseGeneration() { return logBaseGeneration; }
    public long logBaseBytes() { return logBaseBytes; }
    public boolean hasUnclaimedLogOpening() { return logOpening != null && !logClaimed.get(); }

    /** Runs on the host's I/O worker; reads no mutable document or view. */
    public DocumentLoad read() throws IOException {
        if (!state.compareAndSet(CAPTURED, READING)) {
            if (state.get() == CANCELLED) throw new IOException("Open request was cancelled");
            throw new IllegalStateException("Open request has already been performed");
        }
        try {
            operation.checkCancelled();
            DocumentLoad loaded;
            LogDocumentStorage logs = resource.storage() instanceof LogDocumentStorage capable ? capable : null;
            boolean useLog = forceLog && logs != null;
            if (!useLog && autoLogThresholdBytes > 0 && logs != null) {
                try { useLog = logs.size(resource, operation) > autoLogThresholdBytes; }
                catch (IOException unavailable) {
                    operation.checkCancelled();
                    if (!allowMissing) throw unavailable;
                }
            }
            if (useLog) {
                context.previewPolicy(dev.tuink.editor.storage.DocumentPreviewPolicy.LOG);
                LogTailReader reader = logs.openLog(resource, LogReadOptions.DEFAULT.withOpenMode(mode), operation);
                try { logOpening = new LogOpening(reader, reader.poll(operation)); }
                catch (IOException | RuntimeException | Error failure) {
                    try { reader.close(); } catch (IOException close) { failure.addSuppressed(close); }
                    throw failure;
                }
                logBaseGeneration = logOpening.firstFrame().generation();
                reader.preview(context);
                try (var frozen = reader.freeze(operation)) {
                    context.generation(frozen.generation());
                    logBaseGeneration = frozen.generation();
                    logBaseBytes = frozen.byteCount();
                    loaded = frozen.prepare(mode, context);
                }
            } else loaded = resource.storage().load(resource, mode, allowMissing, context);
            loaded = Objects.requireNonNull(loaded, "Storage returned no document");
            operation.checkCancelled();
            if (ImmutableLineSources.sourceOfStrings(loaded.lines()) == null) {
                loaded = DocumentLoad.fromSource(loaded.resource(), ImmutableLineSources.fromStringBacked(loaded.lines()),
                    loaded.metadata(), loaded.baseline(), loaded.disposition());
            }
            DocumentOpenPreview preview = context.preview();
            if (preview != null && !preview.reconciled())
                context.publishPreview(DocumentOpenPreview.fromLoaded(loaded, preview, operation, context.previewPolicy()));
            operation.checkCancelled();
            observed = loaded;
            state.compareAndSet(READING, READY);
            return loaded;
        } catch (IOException | RuntimeException | Error failure) {
            state.compareAndSet(READING, operation.cancelled() ? CANCELLED : FAILED);
            // A valid live tail remains useful even if full editor preparation fails.
            // The owner claims it in its failure callback, or disposes it on abandonment.
            if (operation.cancelled()) releaseUnclaimedLog();
            throw failure;
        }
    }

    /** Returns the admitted result, or null for a read abandoned before publication. */
    public DocumentLoad accept(DocumentLoad loaded) {
        requireOwner();
        if (loaded == null || loaded != observed) {
            throw new IllegalArgumentException("Read result belongs to another open request");
        }
        if (state.get() == CANCELLED) return null;
        if (!state.compareAndSet(READY, ACCEPTED)) {
            throw new IllegalStateException("Open result has already been accepted");
        }
        return loaded;
    }

    /** Abandons a pending read; an already accepted result belongs to its host. */
    public boolean cancel() {
        requireOwner();
        while (true) {
            int current = state.get();
            if (current == ACCEPTED || current == CANCELLED) return false;
            if (state.compareAndSet(current, CANCELLED)) {
                operation.requestCancellation();
                return true;
            }
        }
    }

    public boolean cancelled() { return state.get() == CANCELLED; }

    /** Worker disposal of a cancelled/unclaimed reader; a claimed lease belongs to its host. */
    public void disposeLogOpening() {
        if (Thread.currentThread() == owner) throw new IllegalStateException("Log disposal belongs to a worker");
        releaseUnclaimedLog();
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Open admission belongs to its owner thread");
    }

    private void releaseUnclaimedLog() {
        LogOpening value = logOpening;
        if (value != null && logClaimed.compareAndSet(false, true)) {
            try { value.reader().close(); } catch (IOException ignored) { }
        }
    }
}
