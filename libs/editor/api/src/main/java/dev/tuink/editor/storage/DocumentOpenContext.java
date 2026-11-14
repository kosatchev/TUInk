package dev.tuink.editor.storage;

import java.io.InterruptedIOException;
import java.util.Objects;

/** Detached per-open options and latest bounded preview; retains no owner, view or editor. */
public final class DocumentOpenContext {
    private final ResourceMode resourceMode;
    private final StorageOperation operation;
    private final boolean previewEnabled;
    private volatile DocumentOpenPreview preview;

    public DocumentOpenContext(ResourceMode resourceMode, StorageOperation operation) {
        this(resourceMode, operation, false);
    }

    public DocumentOpenContext(ResourceMode resourceMode, StorageOperation operation, boolean previewEnabled) {
        this.resourceMode = Objects.requireNonNull(resourceMode, "resourceMode");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.previewEnabled = previewEnabled;
    }

    public ResourceMode resourceMode() { return resourceMode; }
    public StorageOperation operation() { return operation; }
    public boolean previewEnabled() { return previewEnabled; }
    public DocumentOpenPreview preview() { return operation.cancelled() ? null : preview; }

    /** Worker publication replaces a single immutable mailbox value, never queues whole-file progress. */
    public void publishPreview(DocumentOpenPreview value) throws InterruptedIOException {
        operation.checkCancelled();
        if (previewEnabled) preview = Objects.requireNonNull(value, "preview");
    }
}
