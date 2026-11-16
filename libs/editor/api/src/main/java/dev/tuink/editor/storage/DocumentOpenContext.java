package dev.tuink.editor.storage;

import java.io.InterruptedIOException;
import java.util.Objects;

/** Detached per-open options and latest bounded preview; retains no owner, view or editor. */
public final class DocumentOpenContext {
    private final ResourceMode resourceMode;
    private final StorageOperation operation;
    private final boolean previewEnabled;
    private volatile DocumentOpenPreview preview;
    private volatile DocumentReadyRange readyRange;
    private volatile DocumentPreviewPolicy previewPolicy;
    private long generation = 1;
    private long decoderRevision;
    private String decoder;

    public DocumentOpenContext(ResourceMode resourceMode, StorageOperation operation) {
        this(resourceMode, operation, false);
    }

    public DocumentOpenContext(ResourceMode resourceMode, StorageOperation operation, boolean previewEnabled) {
        this(resourceMode, operation, previewEnabled, DocumentPreviewPolicy.STANDARD);
    }

    public DocumentOpenContext(ResourceMode resourceMode, StorageOperation operation, boolean previewEnabled,
        DocumentPreviewPolicy previewPolicy) {
        this.resourceMode = Objects.requireNonNull(resourceMode, "resourceMode");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.previewEnabled = previewEnabled;
        this.previewPolicy = Objects.requireNonNull(previewPolicy, "previewPolicy");
    }

    public ResourceMode resourceMode() { return resourceMode; }
    public StorageOperation operation() { return operation; }
    public boolean previewEnabled() { return previewEnabled; }
    public DocumentOpenPreview preview() { return operation.cancelled() ? null : preview; }
    public DocumentReadyRange readyRange() { return operation.cancelled() ? null : readyRange; }
    public DocumentPreviewPolicy previewPolicy() { return previewPolicy; }

    /** Detached read options may be selected after probing whether this open uses Log. */
    public void previewPolicy(DocumentPreviewPolicy policy) { previewPolicy = Objects.requireNonNull(policy); }
    public void generation(long generation) {
        if (generation < 1) throw new IllegalArgumentException("Invalid document generation");
        this.generation = generation;
    }
    public long generation() { return generation; }

    /** Resumes a predecessor's decoder epoch before starting a detached successor in the same generation. */
    public void resumeDecoding(DocumentReadyRange previous) {
        Objects.requireNonNull(previous, "previous");
        if (generation != previous.generation())
            throw new IllegalArgumentException("Cannot resume a decoder from another document generation");
        if (decoderRevision != 0 || readyRange != null)
            throw new IllegalStateException("Decoder continuation must be captured before decoding starts");
        decoder = previous.encodingName();
        decoderRevision = previous.decoderRevision();
    }

    /** Worker-only decoder epoch. A fallback invalidates the previous provisional prefix. */
    public long beginDecoding(String encodingName) {
        Objects.requireNonNull(encodingName, "encodingName");
        if (!encodingName.equals(decoder)) {
            decoder = encodingName;
            decoderRevision++;
            readyRange = null;
        }
        return decoderRevision;
    }

    public void publishReadyRange(DocumentReadyRange value) throws InterruptedIOException {
        operation.checkCancelled();
        if (previewEnabled) readyRange = Objects.requireNonNull(value, "readyRange");
    }

    /** Worker publication replaces a single immutable mailbox value, never queues whole-file progress. */
    public void publishPreview(DocumentOpenPreview value) throws InterruptedIOException {
        operation.checkCancelled();
        if (previewEnabled) preview = Objects.requireNonNull(value, "preview").withSourceGeneration(generation);
    }
}
