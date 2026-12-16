package dev.tuink.editor.session.document;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.DocumentSaveOperations;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.StorageWriteException;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owner-thread save protocol. The host executes returned work on its own worker
 * and returns its opaque completion to the same coordinator. No executor, UI or
 * frontend lifetime is owned here. Detaching a view therefore does not discard
 * a draft or interrupt external publication.
 */
public final class DocumentIoCoordinator {
    public enum State { IDLE, INSPECTING, AWAITING_APPROVAL, WRITING, STOPPED }
    public enum WorkKind { INSPECT, WRITE }
    public enum FailureKind { FAILED_BEFORE_COMMIT, UNKNOWN, CONFIRMED_NOT_PUBLISHED }
    public enum CancelResult { IDLE, CANCELLED, DRAINING_WRITE }

    public sealed interface Transition permits Ready, Approval, Saved, Failed, Ignored {}
    public record Ready(Work work) implements Transition {}
    public record Approval(Confirmation confirmation) implements Transition {}
    public record Saved(DocumentId documentId, long operationId, SavedDocument receipt) implements Transition {}
    public record Failed(DocumentId documentId, long operationId, FailureKind kind, IOException failure)
        implements Transition {}
    public record Ignored(DocumentId documentId, long operationId) implements Transition {}

    private final DocumentSaveSubject subject;
    private final DocumentSaveOperations operations;
    private Operation active;
    private long nextOperationId;
    private boolean stopped;

    DocumentIoCoordinator(DocumentSaveSubject subject, DocumentSaveOperations operations) {
        this.subject = Objects.requireNonNull(subject, "subject");
        this.operations = Objects.requireNonNull(operations, "operations");
    }

    public State state() {
        requireOwner();
        return active == null ? (stopped ? State.STOPPED : State.IDLE) : active.state;
    }

    public boolean busy() { requireOwner(); return active != null; }
    /** File operations stay serialized even when ordinary editing can continue. */
    public boolean editsLocked() { requireOwner(); return active != null && !active.concurrentEdits; }
    public boolean writing() { requireOwner(); return active != null && active.state == State.WRITING; }

    /** Captures current content and version; no provider call occurs here. */
    public Work beginSave() throws IOException {
        return beginSave(false);
    }

    /** A standalone Save may keep accepting edits. Closing and retargeting require an exclusive write. */
    public Work beginBackgroundSave() throws IOException {
        return beginSave(true);
    }

    private Work beginSave(boolean allowEdits) throws IOException {
        requireAvailable();
        var prepared = operations.prepareSave();
        Operation operation = new Operation(nextId(), null);
        Work work = new Work(this, operation, prepared, subject.binding().resource());
        operation.concurrentEdits = allowEdits && prepared.enableConcurrentEdits();
        operation.work = work;
        operation.state = State.WRITING;
        active = operation;
        return work;
    }

    /** Captures a Save As plan without inspecting or writing a resource. */
    public Work beginSaveAs(DocumentResource resource, SaveDisposition disposition, boolean utf8) throws IOException {
        requireAvailable();
        var preparation = operations.prepareSaveAsInput(resource, disposition, utf8);
        Operation operation = new Operation(nextId(), Objects.requireNonNull(disposition, "disposition"));
        Work work = new Work(this, operation, preparation, resource);
        operation.work = work;
        operation.state = State.INSPECTING;
        active = operation;
        return work;
    }

    /**
     * Accepts exactly the completion produced by this work. Old, cancelled and
     * duplicate replies have no effects. A foreign coordinator cannot publish it.
     */
    public Transition accept(Work work, Completion completion) {
        requireOwner();
        requireWork(work);
        Objects.requireNonNull(completion, "completion");
        if (completion.work != work) throw new IllegalArgumentException("Completion belongs to another work item");
        if (completion != work.completion || !completion.finished) {
            throw new IllegalArgumentException("The work has not produced this completion");
        }
        if (active != work.operation || active.work != work || completion.consumed) return ignored(work);
        if (completion.cancelled) {
            Ignored ignored = ignored(work);
            completion.consumed = true;
            active = null;
            return ignored;
        }
        if (completion.failure != null) {
            Failed failed = new Failed(subject.documentId(), work.operation.id, completion.failureKind, completion.failure);
            completion.consumed = true;
            active = null;
            return failed;
        }
        if (work.kind == WorkKind.INSPECT) {
            var inspection = completion.inspection;
            if (work.operation.disposition == SaveDisposition.CREATE_NEW && inspection.exists()) {
                Failed failed = new Failed(subject.documentId(), work.operation.id, FailureKind.FAILED_BEFORE_COMMIT,
                    new IOException("Save target appeared while it was being inspected. Choose the target again."));
                completion.consumed = true;
                active = null;
                return failed;
            }
            Confirmation confirmation = new Confirmation(this, work.operation, inspection);
            Approval approval = new Approval(confirmation);
            completion.consumed = true;
            active.confirmation = confirmation;
            active.state = State.AWAITING_APPROVAL;
            return approval;
        }
        // Prepare both mandatory outcomes before the backend publishes its savepoint.
        Saved saved = new Saved(subject.documentId(), work.operation.id, completion.receipt);
        IOException unpublishedError = new IOException("Storage confirmed the write, but the editor could not publish"
            + " its savepoint. The draft is retained; verify the saved resource before retrying.");
        Failed unpublished = new Failed(subject.documentId(), work.operation.id,
            FailureKind.CONFIRMED_NOT_PUBLISHED, unpublishedError);
        try {
            operations.completeSaved(work.prepared, completion.receipt);
        } catch (RuntimeException | OutOfMemoryError failure) {
            try { unpublishedError.addSuppressed(failure); }
            catch (RuntimeException | Error ignored) { /* The prepared failure still retains the draft. */ }
            completion.consumed = true;
            active = null;
            return unpublished;
        }
        completion.consumed = true;
        active = null;
        return saved;
    }

    /** Approves the exact observation; overwrite confirmation is a host decision. */
    public Transition approve(Confirmation confirmation) {
        return approve(confirmation, false);
    }

    /** The host sets replaceExternalChanges only after explicit approval of the inspected disk version. */
    public Transition approve(Confirmation confirmation, boolean replaceExternalChanges) {
        requireOwner();
        Objects.requireNonNull(confirmation, "confirmation");
        if (confirmation.owner != this) throw new IllegalArgumentException("Approval belongs to another coordinator");
        if (active != confirmation.operation || active.confirmation != confirmation
            || active.state != State.AWAITING_APPROVAL) {
            return new Ignored(subject.documentId(), confirmation.operation.id);
        }
        try {
            var prepared = operations.approveSaveAs(confirmation.inspection, replaceExternalChanges);
            Work work = new Work(this, active, prepared, confirmation.requestedResource());
            Ready ready = new Ready(work);
            active.work = work;
            active.confirmation = null;
            active.state = State.WRITING;
            return ready;
        } catch (IOException failure) {
            Failed result = new Failed(subject.documentId(), active.id, FailureKind.FAILED_BEFORE_COMMIT, failure);
            active = null;
            return result;
        }
    }

    /** Reports executor rejection only when this work has never started. */
    public Transition reject(Work work, IOException failure) {
        requireOwner();
        requireWork(work);
        Objects.requireNonNull(failure, "failure");
        if (active != work.operation || active.work != work) return ignored(work);
        Failed result = new Failed(subject.documentId(), work.operation.id, FailureKind.FAILED_BEFORE_COMMIT, failure);
        if (!work.cancelBeforeStart()) throw new IllegalStateException("Started work must return its actual completion");
        active = null;
        return result;
    }

    /** Cancels preparation; a publication that won the fence must return its real outcome. */
    public CancelResult cancel() {
        requireOwner();
        if (active == null) return CancelResult.IDLE;
        if (active.work != null && !active.work.cancelPreparation()) return CancelResult.DRAINING_WRITE;
        active = null;
        return CancelResult.CANCELLED;
    }

    /** Abandons only this still-current work item, never a later operation or phase. */
    public CancelResult cancel(Work work) {
        requireOwner();
        requireWork(work);
        if (active != work.operation || active.work != work) return CancelResult.IDLE;
        return cancel();
    }

    /** A stale dialog cannot cancel another save or the write it already approved. */
    public CancelResult cancel(Confirmation confirmation) {
        requireOwner();
        Objects.requireNonNull(confirmation, "confirmation");
        if (confirmation.owner != this) throw new IllegalArgumentException("Approval belongs to another coordinator");
        if (active != confirmation.operation || active.confirmation != confirmation
            || active.state != State.AWAITING_APPROVAL) return CancelResult.IDLE;
        return cancel();
    }

    /** Prevents new work. An external publication already in progress remains collectible. */
    public CancelResult stop() {
        requireOwner();
        stopped = true;
        return cancel();
    }

    private long nextId() {
        if (nextOperationId == Long.MAX_VALUE) throw new IllegalStateException("Document operation IDs exhausted");
        return ++nextOperationId;
    }

    private void requireOwner() {
        if (!subject.isOwnerThread()) throw new IllegalStateException("Save operations belong to the subject owner thread");
    }
    private void requireAvailable() {
        requireOwner();
        if (stopped || active != null) throw new IllegalStateException("Document I/O is unavailable");
    }
    private void requireWork(Work work) {
        Objects.requireNonNull(work, "work");
        if (work.owner != this) throw new IllegalArgumentException("Work belongs to another coordinator");
    }
    private Ignored ignored(Work work) { return new Ignored(subject.documentId(), work.operation.id); }

    private static final class Operation {
        private final long id;
        private final SaveDisposition disposition;
        private boolean concurrentEdits;
        private State state;
        private Work work;
        private Confirmation confirmation;
        private Operation(long id, SaveDisposition disposition) { this.id = id; this.disposition = disposition; }
    }

    /** Exact provider observation retained until approval; never a reconstructed path ticket. */
    public static final class Confirmation {
        private final DocumentIoCoordinator owner;
        private final Operation operation;
        private final DocumentSaveOperations.SaveTargetInspection inspection;
        private Confirmation(DocumentIoCoordinator owner, Operation operation,
                             DocumentSaveOperations.SaveTargetInspection inspection) {
            this.owner = owner;
            this.operation = operation;
            this.inspection = inspection;
        }
        public DocumentId documentId() { return owner.subject.documentId(); }
        public long operationId() { return operation.id; }
        public DocumentResource requestedResource() { return inspection.requestedResource(); }
        public DocumentResource physicalResource() { return inspection.physicalResource(); }
        public boolean exists() { return inspection.exists(); }
        public boolean currentTarget() { return inspection.currentTarget(); }
        public SaveDisposition disposition() { return operation.disposition; }
        public boolean requiresOverwriteConfirmation() { return exists() && !currentTarget(); }
    }

    /** One-shot detached task; preparation cancellation races the provider's publication fence. */
    public static final class Work {
        private final DocumentIoCoordinator owner;
        private final Operation operation;
        private final WorkKind kind;
        private final DocumentSaveOperations.SavePreparation preparation;
        private final DocumentSaveOperations.PreparedSave prepared;
        private final DocumentResource resource;
        private final AtomicInteger execution = new AtomicInteger(); // fresh, started, finished, cancelled
        private final Completion completion;
        private final IOException unexpectedFailure;
        private final StorageOperation storageOperation;

        private Work(DocumentIoCoordinator owner, Operation operation, DocumentSaveOperations.SavePreparation preparation,
                     DocumentResource resource) {
            this(owner, operation, WorkKind.INSPECT, preparation, null, resource);
        }
        private Work(DocumentIoCoordinator owner, Operation operation, DocumentSaveOperations.PreparedSave prepared,
                     DocumentResource resource) {
            this(owner, operation, WorkKind.WRITE, null, prepared, resource);
        }
        private Work(DocumentIoCoordinator owner, Operation operation, WorkKind kind,
                     DocumentSaveOperations.SavePreparation preparation, DocumentSaveOperations.PreparedSave prepared,
                     DocumentResource resource) {
            this.owner = owner;
            this.operation = operation;
            this.kind = kind;
            this.preparation = preparation;
            this.prepared = prepared;
            this.resource = resource;
            storageOperation = new StorageOperation(kind == WorkKind.INSPECT
                ? StorageOperation.Phase.INSPECTING : StorageOperation.Phase.STAGING);
            completion = new Completion(this);
            unexpectedFailure = new IOException(kind == WorkKind.WRITE
                ? "The write did not return a confirmed outcome. The editor retains your draft; verify the resource before retrying."
                : "The save target could not be inspected.");
        }
        public DocumentId documentId() { return owner.subject.documentId(); }
        public long operationId() { return operation.id; }
        public WorkKind kind() { return kind; }
        public SaveDisposition disposition() { return operation.disposition; }
        public DocumentResource resource() { return resource; }
        public StorageOperation.Progress progress() { return storageOperation.snapshot(); }
        public boolean publishing() { return storageOperation.publishing(); }

        public Completion perform() {
            if (!execution.compareAndSet(0, 1)) {
                if (execution.get() == 3) return completion;
                throw new IllegalStateException("Document work may execute only once");
            }
            try {
                storageOperation.checkCancelled();
                if (kind == WorkKind.INSPECT) completion.inspection = preparation.inspectTargetWithOperation(storageOperation);
                else completion.receipt = prepared.writeWithOperation(storageOperation);
            } catch (IOException failure) {
                completion.failure = failure;
                completion.failureKind = failure instanceof StorageWriteException write
                    && write.outcome() == StorageWriteException.Outcome.UNKNOWN ? FailureKind.UNKNOWN
                    : FailureKind.FAILED_BEFORE_COMMIT;
                completion.cancelled = storageOperation.cancelled()
                    && completion.failureKind == FailureKind.FAILED_BEFORE_COMMIT;
            } catch (RuntimeException | OutOfMemoryError failure) {
                try { unexpectedFailure.addSuppressed(failure); }
                catch (RuntimeException | Error ignored) { /* Mandatory outcome was allocated before I/O. */ }
                completion.failure = unexpectedFailure;
                completion.failureKind = kind == WorkKind.WRITE ? FailureKind.UNKNOWN : FailureKind.FAILED_BEFORE_COMMIT;
            }
            execution.set(2);
            completion.finished = true;
            return completion;
        }

        private boolean cancelBeforeStart() {
            if (!execution.compareAndSet(0, 3)) return false;
            completion.cancelled = true;
            completion.finished = true;
            return true;
        }

        private boolean cancelPreparation() {
            // A confirmed receipt must advance the savepoint even before the owner collects it.
            if (kind == WorkKind.WRITE && execution.get() == 2) return false;
            if (!storageOperation.requestCancellation()) return false;
            cancelBeforeStart();
            return true;
        }
    }

    /** Opaque worker result; its provenance and publication rights cannot be reconstructed. */
    public static final class Completion {
        private final Work work;
        private DocumentSaveOperations.SaveTargetInspection inspection;
        private SavedDocument receipt;
        private IOException failure;
        private FailureKind failureKind;
        private boolean cancelled;
        private volatile boolean finished;
        private boolean consumed;
        private Completion(Work work) { this.work = work; }
        public boolean succeeded() { return finished && failure == null && !cancelled; }
        /** The detached provider receipt, available only after a successful write. */
        public SavedDocument receipt() { return succeeded() ? receipt : null; }
        public IOException failure() { return failure; }
        public boolean cancelled() { return finished && cancelled; }
    }
}
