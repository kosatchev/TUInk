package dev.tuink.editor.session.document;

import dev.tuink.editor.storage.DocumentSaveOperations;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.DocumentSavePlan;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveAuthorization;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.SaveTarget;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.core.DocumentEditLimitException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns a retained source after its editing owner has retired, without creating an editing engine.
 * External decisions may replace its immutable source and use a bounded snapshot history.
 * The accepted disk version remains separate from the current text and editable format.
 * A host can checkpoint unsaved retained text through the ordinary recovery participant port.
 */
public final class FrozenDocumentSession implements DocumentSaveSubject, AutoCloseable {
    private static final int MAX_EXTERNAL_HISTORY = 100;
    private static final long MAX_EXTERNAL_HISTORY_BYTES = 64L * 1024 * 1024;
    private final Thread ownerThread = Thread.currentThread();
    private final DocumentIoCoordinator io;
    private final DocumentId documentId;
    private final Object externalOwnerKey = new Object();
    private FrozenDocumentSource source;
    private long generation;
    private final dev.tuink.editor.storage.DocumentCheckpoints checkpoints = new dev.tuink.editor.storage.DocumentCheckpoints();
    private Content acceptedDisk;
    private boolean externalDirty;
    private boolean retainedLocalEdits;
    private Deque<ExternalEdit> externalUndo = new ArrayDeque<>();
    private Deque<ExternalEdit> externalRedo = new ArrayDeque<>();

    private record Content(ImmutableLineSource text, DocumentFileMetadata metadata) {
        static Content of(FrozenDocumentSource source) { return new Content(source.text().source(), source.metadata()); }
        long weight() {
            long units = text.utf16Length();
            if (ImmutableLineSources.isInMemory(text) && units >= 0) {
                return Math.addExact(128L + 16L * text.lineCount(), Math.multiplyExact(2L, units));
            }
            long retained = text.retainedContentBytes();
            return retained < 0 ? Long.MAX_VALUE : Math.addExact(128L, retained);
        }
        @Override public boolean equals(Object other) {
            return other == this || other instanceof Content content && metadata.equals(content.metadata)
                && ImmutableLineSources.equalSources(text, content.text);
        }
        @Override public int hashCode() { return 31 * metadata.hashCode() + text.lineCount(); }
    }
    private record ExternalEdit(Content before, Content after) {
        long weight() { return Math.addExact(before.weight(), after.weight()); }
    }

    private FrozenDocumentSession(FrozenDocumentSource source, boolean retainedLocalEdits) {
        this.retainedLocalEdits = retainedLocalEdits;
        this.source = Objects.requireNonNull(source, "source");
        documentId = source.text().documentId();
        io = new DocumentIoCoordinator(this, new SaveOperations());
        acceptedDisk = Content.of(source);
        externalDirty = source.binding().resource() == null;
    }

    public static FrozenDocumentSession create(FrozenDocumentSource source) { return new FrozenDocumentSession(source, false); }

    public static FrozenDocumentSession create(FrozenDocumentSource source, boolean retainedLocalEdits) {
        return new FrozenDocumentSession(source, retainedLocalEdits);
    }
    public boolean hasLocalEdits() { requireOwner(); return retainedLocalEdits || externalDirty; }

    public FrozenDocumentSource source() { requireOwner(); return source; }
    public long generation() { requireOwner(); return generation; }
    @Override public DocumentId documentId() { return documentId; }
    @Override public dev.tuink.editor.storage.DocumentCheckpoints localHistory() { requireOwner(); if (checkpoints.enabled()) checkpoints.observeDetached(source.text().source(), source.metadata()); return checkpoints; }
    @Override public boolean isOwnerThread() { return Thread.currentThread() == ownerThread; }
    @Override public ResourceBinding binding() { requireOwner(); return source.binding(); }
    @Override public DocumentFileMetadata metadata() { requireOwner(); return source.metadata(); }
    @Override public DocumentIoCoordinator io() { return io; }
    @Override public DocumentOpenMode reopenMode() { requireOwner(); return source.reopenMode(); }
    @Override public boolean unsavedExternalChanges() { requireOwner(); return externalDirty; }
    @Override public boolean canUndoExternal() { requireOwner(); return editable() && !externalUndo.isEmpty(); }
    @Override public boolean canRedoExternal() { requireOwner(); return editable() && !externalRedo.isEmpty(); }

    @Override public boolean acceptExternal(ResourceBinding expected, DocumentLoad loaded, boolean update) {
        requireOwner();
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(loaded, "loaded");
        if (!editable() || !source.binding().equals(expected) || !eligible(expected, loaded)) return false;
        ImmutableLineSource incoming = ImmutableLineSources.sourceOfStrings(loaded.lines());
        if (!ImmutableLineSources.isInMemory(source.text().source())
            || incoming != null && !ImmutableLineSources.isInMemory(incoming)) {
            throw new IllegalStateException("Provider-backed external text requires a prepared worker comparison");
        }
        PreparedExternal prepared = prepareExternal();
        try {
            return acceptExternal(prepared, prepared.compare(loaded, StorageOperation.untracked()), update);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Captures only immutable input and an opaque owner key before dispatching an external read. */
    public PreparedExternal prepareExternal() {
        requireOwner();
        return new PreparedExternal(externalOwnerKey, source, generation);
    }

    /** Admits exactly one matching comparison while its root, revision and binding remain current. */
    public boolean acceptExternal(PreparedExternal prepared, ExternalComparison comparison, boolean update) {
        requireOwner();
        Objects.requireNonNull(prepared, "prepared");
        Objects.requireNonNull(comparison, "comparison");
        if (prepared.ownerKey != externalOwnerKey || comparison.prepared != prepared || prepared.completed != comparison) {
            throw new IllegalArgumentException("External comparison belongs to another frozen source");
        }
        if (!editable() || prepared.captured != source || prepared.generation != generation
            || prepared.captured.text().revision() != source.text().revision()
            || !prepared.captured.binding().equals(source.binding()) || !comparison.eligible
            || !prepared.accepted.compareAndSet(false, true)) return false;
        ResourceBinding expected = prepared.captured.binding();
        DocumentLoad loaded = comparison.loaded;
        try {
            requireGeneration();
            Content current = Content.of(source);
            Content disk = comparison.disk;
            boolean changed = comparison.changed;
            Deque<ExternalEdit> undo = externalUndo;
            Deque<ExternalEdit> redo = update ? new ArrayDeque<>() : externalRedo;
            if (update && changed) {
                ExternalEdit entry = new ExternalEdit(current, disk);
                if (entry.weight() > MAX_EXTERNAL_HISTORY_BYTES) throw new DocumentEditLimitException();
                undo = new ArrayDeque<>(externalUndo);
                undo.addFirst(entry);
                trimHistory(undo, redo);
            }
            DocumentSnapshot text = update && changed ? snapshot(disk) : source.text();
            var binding = new ResourceBinding(expected.resource(), SaveDisposition.REPLACE_EXISTING, loaded.baseline());
            FrozenDocumentSource next = new FrozenDocumentSource(text, update ? disk.metadata() : source.metadata(), binding,
                DocumentOpenMode.forMetadata(loaded.metadata()));
            if (update && changed) releaseHistoricalCache(current, disk);
            source = next;
            acceptedDisk = disk;
            externalDirty = !update && changed;
            if (update) retainedLocalEdits = false;
            externalUndo = undo;
            externalRedo = redo;
            generation++;
            return true;
        } catch (OutOfMemoryError | ArithmeticException exhausted) { throw new DocumentEditLimitException(); }
    }

    private static boolean eligible(ResourceBinding expected, DocumentLoad loaded) {
        return expected.resource() != null && expected.disposition() == SaveDisposition.REPLACE_EXISTING
            && loaded.disposition() == SaveDisposition.REPLACE_EXISTING && loaded.baseline() != null
            && loaded.resource().storage() == expected.resource().storage()
            && loaded.resource().id().equals(expected.resource().id());
    }

    public static final class PreparedExternal {
        private final Object ownerKey;
        private final FrozenDocumentSource captured;
        private final long generation;
        private final AtomicBoolean started = new AtomicBoolean();
        private final AtomicBoolean accepted = new AtomicBoolean();
        private volatile ExternalComparison completed;

        private PreparedExternal(Object ownerKey, FrozenDocumentSource captured, long generation) {
            this.ownerKey = ownerKey;
            this.captured = captured;
            this.generation = generation;
        }

        /** Full text/EOL comparisons and temporary admission execute on a worker, never on the live owner. */
        public ExternalComparison compare(DocumentLoad loaded, StorageOperation operation) throws IOException {
            Objects.requireNonNull(loaded, "loaded");
            Objects.requireNonNull(operation, "operation").checkCancelled();
            if (!started.compareAndSet(false, true)) throw new IllegalStateException("External comparison already performed");
            try {
                boolean valid = eligible(captured.binding(), loaded);
                Content current = Content.of(captured);
                Content disk = valid ? imported(loaded, current, operation) : current;
                operation.checkCancelled();
                ExternalComparison result = new ExternalComparison(this, loaded, disk, valid, disk != current);
                completed = result;
                return result;
            } catch (OutOfMemoryError | ArithmeticException exhausted) {
                throw new DocumentEditLimitException();
            }
        }
    }

    public static final class ExternalComparison {
        private final PreparedExternal prepared;
        private final DocumentLoad loaded;
        private final Content disk;
        private final boolean eligible;
        private final boolean changed;

        private ExternalComparison(PreparedExternal prepared, DocumentLoad loaded, Content disk,
            boolean eligible, boolean changed) {
            this.prepared = prepared;
            this.loaded = loaded;
            this.disk = disk;
            this.eligible = eligible;
            this.changed = changed;
        }

        public boolean changed() { return changed; }
    }

    @Override public boolean undoExternal() { return replayExternal(true); }
    /** Retained documents share the same text/format and baseline semantics as a live editor. */
    public boolean replaceContent(long expectedRevision, ImmutableLineSource text, DocumentFileMetadata metadata) {
        requireOwner();
        if (!editable() || source.text().revision() != expectedRevision) return false;
        if (!metadata.isCompatibleWithLineCount(text.lineCount())) throw new IllegalArgumentException("Incompatible version format");
        try {
            requireGeneration();
            Content before = Content.of(source), after = new Content(text, metadata);
            var entry = new ExternalEdit(before, after);
            if (entry.weight() > MAX_EXTERNAL_HISTORY_BYTES) throw new DocumentEditLimitException();
            var undo = new ArrayDeque<>(externalUndo); var redo = new ArrayDeque<ExternalEdit>();
            undo.addFirst(entry); trimHistory(undo, redo);
            var next = new FrozenDocumentSource(snapshot(after), metadata, source.binding(), source.reopenMode());
            releaseHistoricalCache(before, after);
            source = next; externalUndo = undo; externalRedo = redo;
            externalDirty = source.binding().resource() == null || !after.equals(acceptedDisk);
            generation++; return true;
        } catch (OutOfMemoryError | ArithmeticException exhausted) { throw new DocumentEditLimitException(); }
    }
    @Override public boolean redoExternal() { return replayExternal(false); }

    private boolean replayExternal(boolean undoing) {
        requireOwner();
        if (!editable()) return false;
        Deque<ExternalEdit> from = undoing ? externalUndo : externalRedo;
        if (from.isEmpty()) return false;
        try {
            requireGeneration();
            ExternalEdit entry = from.getFirst();
            Content content = undoing ? entry.before() : entry.after();
            var next = new FrozenDocumentSource(snapshot(content), content.metadata(), source.binding(), source.reopenMode());
            Deque<ExternalEdit> undo = new ArrayDeque<>(externalUndo);
            Deque<ExternalEdit> redo = new ArrayDeque<>(externalRedo);
            (undoing ? undo : redo).removeFirst();
            (undoing ? redo : undo).addFirst(entry);
            boolean dirty = source.binding().resource() == null || !content.equals(acceptedDisk);
            releaseHistoricalCache(Content.of(source), content);
            source = next;
            externalDirty = dirty;
            externalUndo = undo;
            externalRedo = redo;
            generation++;
            return true;
        } catch (OutOfMemoryError | ArithmeticException exhausted) { throw new DocumentEditLimitException(); }
    }

    private static void releaseHistoricalCache(Content historical, Content current) {
        if (historical.text() != current.text()
            && historical.text().contentIdentity() != current.text().contentIdentity()) {
            historical.text().releaseRebuildableCaches();
        }
    }

    private boolean editable() { return !io.busy() && io.state() != DocumentIoCoordinator.State.STOPPED; }
    private void requireGeneration() {
        if (generation == Long.MAX_VALUE || source.text().revision() == Long.MAX_VALUE) throw new DocumentEditLimitException();
    }
    private DocumentSnapshot snapshot(Content content) {
        return DocumentSnapshot.fromSource(documentId, source.text().revision() + 1, content.text());
    }
    private static Content imported(DocumentLoad loaded, Content current, StorageOperation operation) throws IOException {
        ImmutableLineSource text = ImmutableLineSources.sourceOfStrings(loaded.lines());
        if (text == null) text = ImmutableLineSources.fromStringBacked(loaded.lines());
        Runtime runtime = Runtime.getRuntime();
        long available = Math.max(0L, runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()));
        boolean sameText = current.text().lineCount() == text.lineCount();
        boolean sameRoot = text == current.text() || text.contentIdentity() == current.text().contentIdentity();
        boolean memory = ImmutableLineSources.isInMemory(text);
        if (!memory) {
            long retained = text.retainedBytes();
            long bytes = retained < 0 ? Long.MAX_VALUE : Math.addExact(128 * 1024L, retained);
            if (bytes > available / 2) throw new DocumentEditLimitException();
        }
        if (!sameRoot) {
            if (memory && 128 * 1024L + 64L * text.lineCount() > available / 2) throw new DocumentEditLimitException();
            ArrayList<ImmutableText> shared = memory ? new ArrayList<>(text.lineCount()) : null;
            long bytes = 128 * 1024L + 64L * text.lineCount();
            for (int index = 0; index < text.lineCount() && (shared != null || sameText); index++) {
                operation.checkCancelled();
                ImmutableText line = ImmutableLineSources.readLine(text, index, operation);
                ImmutableText previous = index < current.text().lineCount()
                    ? ImmutableLineSources.readLine(current.text(), index, operation) : null;
                boolean unchanged = previous != null && previous.equals(line);
                if (!unchanged) sameText = false;
                if (shared != null) {
                    if (!unchanged) bytes = Math.addExact(bytes, 4L * line.length());
                    if (bytes > available / 2) throw new DocumentEditLimitException();
                    shared.add(unchanged ? previous : line);
                }
            }
            if (shared != null) text = ImmutableLineSources.fromImmutableLines(shared);
        }
        boolean sameFormat = sameMetadata(current.metadata(), loaded.metadata(), operation);
        if (sameText && sameFormat) return current;
        return new Content(sameText ? current.text() : text, sameFormat ? current.metadata() : loaded.metadata());
    }

    private static boolean sameMetadata(DocumentFileMetadata first, DocumentFileMetadata second,
        StorageOperation operation) throws IOException {
        if (first == second) return true;
        if (!first.charset().equals(second.charset()) || first.bomKind() != second.bomKind()
            || !first.defaultLineSeparator().equals(second.defaultLineSeparator())
            || first.lineSeparators().size() != second.lineSeparators().size()) return false;
        if (LineSeparatorSequence.sameSourceRanges(first.lineSeparators(), second.lineSeparators())) return true;
        for (int index = 0; index < first.lineSeparators().size(); index++) {
            operation.checkCancelled();
            if (!LineSeparatorSequence.read(first.lineSeparators(), index, operation)
                .equals(LineSeparatorSequence.read(second.lineSeparators(), index, operation))) return false;
        }
        return true;
    }
    private static void trimHistory(Deque<ExternalEdit> undo, Deque<ExternalEdit> redo) {
        long bytes = 0L;
        for (ExternalEdit entry : undo) bytes = Math.addExact(bytes, entry.weight());
        for (ExternalEdit entry : redo) bytes = Math.addExact(bytes, entry.weight());
        while (undo.size() > MAX_EXTERNAL_HISTORY || bytes > MAX_EXTERNAL_HISTORY_BYTES)
            bytes -= undo.removeLast().weight();
    }

    @Override public boolean relocateResource(ResourceBinding expected, ResourceBinding replacement) {
        requireOwner();
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(replacement, "replacement");
        if (io.busy()) throw new IllegalStateException("Frozen source is busy saving");
        if (!source.binding().equals(expected)) return false;
        if (expected.equals(replacement)) return true;
        if (generation == Long.MAX_VALUE) throw new IllegalStateException("Frozen source generation exhausted");
        FrozenDocumentSource next = new FrozenDocumentSource(source.text(), source.metadata(), replacement,
            source.reopenMode());
        source = next;
        if (replacement.resource() == null) externalDirty = true;
        generation++;
        return true;
    }

    /** Stops new work; a write past its publication fence still returns its real receipt to this owner. */
    @Override public void close() { io.stop(); }

    private void requireOwner() {
        if (!isOwnerThread()) throw new IllegalStateException("Frozen source belongs to its owner thread");
    }

    private Capture capture(DocumentResource resource, SaveDisposition disposition, boolean utf8) throws IOException {
        requireOwner();
        if (resource == null) throw new IOException("No file selected");
        if (generation == Long.MAX_VALUE) throw new IOException("Frozen source generation exhausted");
        try {
            DocumentFileMetadata metadata = source.metadata();
            if (utf8) metadata = new DocumentFileMetadata(StandardCharsets.UTF_8, BomKind.NONE,
                metadata.defaultLineSeparator(), metadata.lineSeparators());
            var request = DocumentSave.fromSource(resource, source.text().source(), metadata,
                source.binding().version(), disposition);
            return new Capture(this, source, generation, new DocumentSavePlan(request, source.binding()));
        } catch (OutOfMemoryError exhausted) {
            throw new IOException("Not enough memory to prepare the save", exhausted);
        }
    }

    private void requireUnchanged(Capture capture) {
        requireOwner();
        if (capture.owner != this || capture.source != source || capture.generation != generation) {
            throw new IllegalArgumentException("Save capture belongs to another frozen source state");
        }
    }

    private final class SaveOperations implements DocumentSaveOperations {
        @Override public FrozenDocumentSession.Write prepareSave() throws IOException {
            Capture capture = capture(source.binding().resource(), source.binding().disposition(), false);
            return new Write(capture, new SaveAuthorization.Current());
        }

        @Override public Capture prepareSaveAsInput(DocumentResource resource, SaveDisposition disposition,
            boolean utf8) throws IOException {
            return capture(resource, disposition, utf8);
        }

        @Override public FrozenDocumentSession.Write approveSaveAs(DocumentSaveOperations.SaveTargetInspection inspection) {
            return approveSaveAs(inspection, false);
        }

        @Override public FrozenDocumentSession.Write approveSaveAs(DocumentSaveOperations.SaveTargetInspection inspection,
            boolean replaceExternalChanges) {
            if (!(inspection instanceof Inspection observed)) {
                throw new IllegalArgumentException("Inspection belongs to another save subject");
            }
            requireUnchanged(observed.capture);
            return new Write(observed.capture, new SaveAuthorization.Approved(observed.target, replaceExternalChanges));
        }

        @Override public void completeSaved(DocumentSaveOperations.PreparedSave prepared, SavedDocument receipt) {
            if (!(prepared instanceof Write write)) {
                throw new IllegalArgumentException("Prepared write belongs to another save subject");
            }
            requireUnchanged(write.capture);
            if (write.completed || !write.write.produced(receipt)) {
                throw new IllegalStateException("Receipt does not belong to this unchanged frozen source and write");
            }
            ResourceBinding binding = new ResourceBinding(receipt.resource(), SaveDisposition.REPLACE_EXISTING, receipt.baseline());
            FrozenDocumentSource next = new FrozenDocumentSource(source.text(), receipt.metadata(), binding,
                dev.tuink.editor.storage.DocumentOpenMode.forMetadata(receipt.metadata()));
            Content accepted = Content.of(next);
            write.completed = true;
            source = next;
            acceptedDisk = accepted;
            externalDirty = false;
            retainedLocalEdits = false;
            if (checkpoints.enabled()) {
                checkpoints.observeDetached(write.capture.source.text().source(), write.capture.source.metadata());
                checkpoints.capture(next.text().source(), receipt.metadata(), binding, dev.tuink.editor.storage.DocumentCheckpoints.Kind.SAVED);
            }
            generation++;
        }
    }

    private static final class Capture implements DocumentSaveOperations.SavePreparation {
        private final FrozenDocumentSession owner;
        private final FrozenDocumentSource source;
        private final long generation;
        private final DocumentSavePlan plan;

        private Capture(FrozenDocumentSession owner, FrozenDocumentSource source, long generation, DocumentSavePlan plan) {
            this.owner = owner;
            this.source = source;
            this.generation = generation;
            this.plan = plan;
        }

        @Override public Inspection inspectTarget() throws IOException {
            return inspectTargetWithOperation(StorageOperation.untracked());
        }
        @Override public Inspection inspectTargetWithOperation(StorageOperation operation) throws IOException {
            return new Inspection(this, plan.inspect(operation));
        }
        @Override public SaveDisposition disposition() { return plan.request().disposition(); }
    }

    private record Inspection(Capture capture, SaveTarget target) implements DocumentSaveOperations.SaveTargetInspection {
        @Override public DocumentResource requestedResource() { return target.requestedResource(); }
        @Override public DocumentResource physicalResource() { return target.physicalResource(); }
        @Override public boolean exists() { return target.exists(); }
        @Override public boolean currentTarget() { return target.currentTarget(); }
    }

    private static final class Write implements DocumentSaveOperations.PreparedSave {
        private final Capture capture;
        private final DocumentSavePlan.PreparedWrite write;
        private boolean completed;

        private Write(Capture capture, SaveAuthorization authorization) {
            this.capture = capture;
            write = capture.plan.prepare(authorization);
        }

        @Override public SavedDocument write() throws IOException { return write.write(); }
        @Override public SavedDocument writeWithOperation(StorageOperation operation) throws IOException {
            return write.write(operation);
        }
    }
}
