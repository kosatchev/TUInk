package dev.tuink.core;

import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.backend.PreparedDocumentEdit;
import dev.tuink.editor.backend.DocumentBackend;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.recovery.RecoveryDocument;
import dev.tuink.editor.recovery.RecoveryCheckpoint;
import dev.tuink.editor.document.TextEdit;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.document.WorkspaceEdit;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.PreparedFormatChange;
import java.io.IOException;
import java.util.AbstractList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Core implementation of the session's neutral document port. Frontend composition
 * retains its own rendering view; this backend exposes only values and commands.
 */
public final class CoreDocumentBackend implements DocumentBackend {
    private final DocumentId documentId;
    private final EditorDocument document;
    private TabSession defaultView;
    private final ViewId defaultViewId;
    private final Thread ownerThread;
    private final Map<ViewId, TabSession> views = new HashMap<>();
    private final Object preparedEditOwner = new Object();
    private final Object preparedExternalOwner = new Object();

    private CoreDocumentBackend(DocumentId documentId, TabSession defaultView) {
        this.documentId = Objects.requireNonNull(documentId, "documentId");
        this.defaultView = Objects.requireNonNull(defaultView, "defaultView");
        this.document = defaultView.engine().document();
        document.requireOwnerThread();
        this.ownerThread = Thread.currentThread();
        this.defaultViewId = registerView(defaultView);
    }

    /** Creates a logical view whose initial text starts at revision zero. */
    public static CoreDocumentBackend create(DocumentId documentId, List<String> initialLines) {
        DocumentSnapshot checked = new DocumentSnapshot(documentId, 0, initialLines);
        SimpleLineBuffer buffer = new SimpleLineBuffer();
        buffer.setLine(0, checked.line(0));
        for (int line = 1; line < checked.lineCount(); line++) {
            buffer.insertLine(line, checked.line(line));
        }
        EditorDocument document = new EditorDocument(new TextModel(buffer));
        TabSession view = document.attach(LogicalEditorTextLayout::new, new EditorClipboard());
        return new CoreDocumentBackend(documentId, view);
    }

    /** Adopts an existing frontend view without replacing its document or history. */
    public static CoreDocumentBackend adopt(DocumentId documentId, TabSession existingView) {
        return new CoreDocumentBackend(documentId, existingView);
    }

    /** Registers a frontend-owned view of the same document on its original owner. */
    public ViewId registerView(TabSession view) {
        requireOwnerThread();
        Objects.requireNonNull(view, "view");
        if (view.engine().document() != document) {
            throw new IllegalArgumentException("A registered view must belong to this document");
        }
        ViewId id = new ViewId(view.state().viewId());
        if (view.state().detachedView()) throw new IllegalArgumentException("A retired view cannot be registered again");
        TabSession previous = views.putIfAbsent(id, view);
        if (previous != null && previous != view) {
            throw new IllegalArgumentException("View identity is already registered");
        }
        if (previous == null && views.size() == 1 && defaultView != view) {
            // A logical document engine can bridge an interval without views.
            document.detach(defaultView.state());
            defaultView = view;
        }
        return id;
    }

    @Override public DocumentId documentId() { return documentId; }
    @Override public dev.tuink.editor.storage.DocumentCheckpoints localHistory() { requireOwnerThread(); document.history.checkpoints.observeState(document.history.checkpointNamespace, document.history.currentDocumentStateId); return document.history.checkpoints; }
    @Override public boolean isOwnerThread() { return Thread.currentThread() == ownerThread; }
    @Override public ViewId defaultViewId() { return defaultViewId; }

    @Override
    public boolean ownsView(ViewId viewId) {
        requireOwnerThread();
        return views.containsKey(Objects.requireNonNull(viewId, "viewId"));
    }

    @Override
    public ViewId attachView() {
        requireOwnerThread();
        return registerView(document.attach(LogicalEditorTextLayout::new, new EditorClipboard()));
    }

    @Override
    public void detachView(ViewId viewId) {
        TabSession removed = requireView(viewId);
        TabSession replacement = defaultView;
        if (removed == defaultView) {
            replacement = views.values().stream().filter(view -> view != removed).findFirst().orElse(null);
            if (replacement == null) {
                replacement = document.attach(LogicalEditorTextLayout::new, new EditorClipboard());
            }
        }
        document.detach(removed.state());
        views.remove(viewId);
        defaultView = replacement;
    }

    @Override
    public long revision() {
        requireOwnerThread();
        return document.model().revision();
    }

    @Override
    public long stateRevision() {
        requireOwnerThread();
        return defaultView.engine().recoveryRevision();
    }

    @Override
    public ViewSnapshot view(ViewId viewId) {
        TabSession view = requireView(viewId);
        return snapshotView(viewId, view, view.state().getSelectionAnchor());
    }

    /** A replaced empty match is a candidate at the caret. Only the worker reads
     * the line to decide whether that empty match still exists. */
    public ViewSnapshot searchView(ViewId viewId, String query, SearchOptions options, boolean next) {
        TabSession view = requireView(viewId);
        Position anchor = next && view.engine().resumesReplacement(query, options)
            ? view.state().getCursor() : view.state().getSelectionAnchor();
        return snapshotView(viewId, view, anchor);
    }

    private ViewSnapshot snapshotView(ViewId viewId, TabSession view, Position anchor) {
        return new ViewSnapshot(documentId, viewId, document.model().revision(),
            view.engine().navigationRevision(), position(view.state().getCursor()), position(anchor));
    }

    @Override
    public long viewRevision(ViewId viewId) {
        return requireView(viewId).engine().navigationRevision();
    }

    @Override
    public DocumentSnapshot snapshot() {
        requireOwnerThread();
        TextModel model = document.model();
        return DocumentSnapshot.fromSource(documentId, model.revision(), model.captureLineSource());
    }

    @Override
    public Status status() {
        requireOwnerThread();
        EditorEngine engine = defaultView.engine();
        return new Status(engine.resourceBinding(), document.model().fileMetadata(),
            defaultView.state().isDirty(), engine.recoveryRevision());
    }

    @Override
    public boolean relocateResource(ResourceBinding expected, ResourceBinding replacement) {
        requireOwnerThread();
        return defaultView.engine().relocateResource(expected, replacement);
    }

    @Override public boolean acceptExternal(ResourceBinding expected, DocumentLoad loaded, boolean update) {
        requireOwnerThread();
        return defaultView.engine().acceptExternal(expected, loaded, update);
    }

    @Override public PreparedExternalDocument prepareExternal(ResourceBinding expected) {
        requireOwnerThread();
        EditorEngine engine = defaultView.engine();
        return new ExternalPreparation(preparedExternalOwner, documentId, document.model().revision(),
            engine.recoveryRevision(), engine.captureExternalPreparation(expected));
    }

    @Override public boolean acceptExternal(PreparedExternalDocument prepared,
        PreparedExternalDocument.Comparison comparison, boolean update) {
        requireOwnerThread();
        if (!(prepared instanceof ExternalPreparation work) || work.owner != preparedExternalOwner
            || !(comparison instanceof ExternalComparison result) || result.work != work || work.completed != result)
            throw new IllegalArgumentException("External comparison belongs to another owner or preparation");
        if (result.consumed || result.cancelled() || document.model().revision() != work.revision
            || defaultView.engine().recoveryRevision() != work.stateRevision) return false;
        try {
            boolean accepted = defaultView.engine().acceptExternal(work.input, result.result, update, result.operation);
            if (accepted) result.consumed = true;
            return accepted;
        } catch (RuntimeException | Error failure) {
            if (document.model().revision() == work.revision
                && defaultView.engine().recoveryRevision() == work.stateRevision && result.operation.publishing()) {
                try { result.operation.resumePreparation(); }
                catch (IOException cancelled) { failure.addSuppressed(cancelled); }
            }
            throw failure;
        }
    }

    private static final class ExternalPreparation implements PreparedExternalDocument {
        private final Object owner;
        private final DocumentId documentId;
        private final long revision, stateRevision;
        private final EditorEngine.ExternalInput input;
        private boolean started;
        private volatile ExternalComparison completed;
        private ExternalPreparation(Object owner, DocumentId documentId, long revision, long stateRevision,
            EditorEngine.ExternalInput input) {
            this.owner = owner; this.documentId = documentId; this.revision = revision;
            this.stateRevision = stateRevision; this.input = input;
        }
        @Override public DocumentId documentId() { return documentId; }
        @Override public ResourceBinding binding() { return input.expected(); }
        @Override public synchronized Comparison compare(DocumentLoad loaded, StorageOperation operation) throws IOException {
            if (started) throw new IllegalStateException("External comparison already performed");
            started = true;
            EditorEngine.ExternalResult result = EditorEngine.compareExternal(input, loaded,
                Objects.requireNonNull(operation, "operation"));
            ExternalComparison comparison = new ExternalComparison(this, result, operation);
            completed = comparison;
            return comparison;
        }
    }

    private static final class ExternalComparison implements PreparedExternalDocument.Comparison {
        private final ExternalPreparation work;
        private final EditorEngine.ExternalResult result;
        private final StorageOperation operation;
        private boolean consumed;
        private ExternalComparison(ExternalPreparation work, EditorEngine.ExternalResult result, StorageOperation operation) {
            this.work = work; this.result = result; this.operation = operation;
        }
        @Override public boolean eligible() { return result.eligible(); }
        @Override public boolean changed() { return result.eligible() && !result.same(); }
        @Override public boolean cancelled() { return operation.cancelled(); }
    }

    @Override public dev.tuink.editor.storage.DocumentOpenMode reopenMode() {
        requireOwnerThread();
        return document.model().reopenMode();
    }

    @Override
    public PreparedFormatChange prepareFormatChange(DocumentFormatSpec spec) {
        requireOwnerThread();
        return defaultView.engine().prepareFormatChange(spec);
    }

    @Override
    public boolean finalNewline() {
        requireOwnerThread();
        TextModel model = document.model();
        return model.lineCount() > 1 && model.lineText(model.lineCount() - 1).length() == 0;
    }

    @Override
    public DocumentCommandResult.Applied execute(DocumentCommandTarget target, DocumentCommand command) {
        requireOwnerThread();
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(command, "command");
        return requireTarget(target).engine().executeCommand(target, command);
    }

    private TabSession requireTarget(DocumentCommandTarget target) {
        if (!documentId.equals(target.documentId())) {
            throw new IllegalArgumentException("Command belongs to another document");
        }
        TabSession view = requireView(target.viewId());
        if (document.model().revision() != target.revision()) {
            throw new IllegalStateException("Command target is stale");
        }
        if (view.engine().recoveryRevision() != target.stateRevision()) {
            throw new IllegalStateException("Command document state is stale");
        }
        if (view.engine().navigationRevision() != target.viewRevision()) {
            throw new IllegalStateException("Command target is stale");
        }
        return view;
    }

    @Override public PreparedDocumentEdit prepareDocumentEdit(DocumentCommandTarget target, DocumentCommand command) {
        requireOwnerThread();
        Objects.requireNonNull(target, "target");
        if (!(command instanceof DocumentCommand.Search search))
            throw new IllegalArgumentException("Only search commands support detached preparation");
        TabSession view = requireTarget(target);
        return new PreparedEdit(preparedEditOwner, target, view.engine().captureSearchPreparation(search));
    }

    @Override public DocumentCommandResult.Applied acceptDocumentEdit(PreparedDocumentEdit prepared,
        PreparedDocumentEdit.Completion completion) {
        requireOwnerThread();
        if (!(prepared instanceof PreparedEdit work) || work.owner != preparedEditOwner
            || !(completion instanceof EditCompletion result) || result.work != work || work.completed != result)
            throw new IllegalArgumentException("The prepared edit belongs to another owner or preparation");
        if (result.consumed) throw new IllegalStateException("A prepared edit may be accepted only once");
        TabSession view = requireTarget(work.target);
        if (result.cancelled()) throw new java.util.concurrent.CancellationException("Document operation was cancelled");
        try {
            DocumentCommandResult.Applied accepted = view.engine().acceptSearch(work.target, result.result, result.operation);
            result.consumed = true;
            return accepted;
        } catch (RuntimeException | Error failure) {
            if (document.model().revision() == work.target.revision()
                && view.engine().recoveryRevision() == work.target.stateRevision()
                && view.engine().navigationRevision() == work.target.viewRevision()
                && result.operation.publishing()) {
                try { result.operation.resumePreparation(); }
                catch (IOException cancelled) { failure.addSuppressed(cancelled); }
            }
            throw failure;
        }
    }

    /** Static worker inputs deliberately retain no CoreDocumentBackend or originating EditorEngine. */
    private static final class PreparedEdit implements PreparedDocumentEdit {
        private final Object owner;
        private final DocumentCommandTarget target;
        private final EditorEngine.SearchInput input;
        private volatile EditCompletion completed;
        private boolean started;
        private PreparedEdit(Object owner, DocumentCommandTarget target, EditorEngine.SearchInput input) {
            this.owner = owner; this.target = target; this.input = input;
        }
        @Override public DocumentCommandTarget target() { return target; }
        @Override public synchronized Completion perform(StorageOperation operation) throws IOException {
            if (started) throw new IllegalStateException("A prepared edit may run only once");
            started = true;
            EditorEngine.SearchResult result = EditorEngine.performSearch(input, Objects.requireNonNull(operation, "operation"));
            EditCompletion completion = new EditCompletion(this, result, operation);
            completed = completion;
            return completion;
        }
    }

    private static final class EditCompletion implements PreparedDocumentEdit.Completion {
        private final PreparedEdit work;
        private final EditorEngine.SearchResult result;
        private final StorageOperation operation;
        private boolean consumed;
        private EditCompletion(PreparedEdit work, EditorEngine.SearchResult result, StorageOperation operation) {
            this.work = work; this.result = result; this.operation = operation;
        }
        @Override public DocumentCommandTarget target() { return work.target; }
        @Override public boolean textChanged() { return result.textChanged(); }
        @Override public boolean performed() { return result.performed(); }
        @Override public int affectedCount() { return result.count(); }
        @Override public boolean cancelled() { return operation.cancelled(); }
    }

    @Override
    public <T> T applyWorkspaceEdit(WorkspaceEdit edit, Function<Boolean, T> prepareResult) {
        requireOwnerThread();
        Objects.requireNonNull(edit, "edit");
        Objects.requireNonNull(prepareResult, "prepareResult");
        if (!documentId.equals(edit.documentId()) || document.model().revision() != edit.expectedRevision()) {
            throw new IllegalArgumentException("Workspace edit does not match this document revision");
        }
        List<TextReplacement> replacements = new AbstractList<>() {
            @Override public int size() { return edit.edits().size(); }
            @Override public TextReplacement get(int index) {
                TextEdit replacement = edit.edits().get(index);
                return new TextReplacement(position(replacement.range().start()), position(replacement.range().end()),
                    replacement.replacement());
            }
        };
        return defaultView.engine().applyTextReplacements(replacements, prepareResult);
    }

    @Override
    public <T> T undo(Function<Boolean, T> prepareResult) {
        requireOwnerThread();
        return defaultView.engine().undo(prepareResult);
    }
    @Override public <T> T replaceContent(long expectedRevision, dev.tuink.editor.document.ImmutableLineSource source,
            dev.tuink.editor.storage.DocumentFileMetadata metadata, Function<Boolean, T> prepareResult) {
        requireOwnerThread();
        if (document.model().revision() != expectedRevision) throw new IllegalArgumentException("Document revision changed");
        return defaultView.engine().replaceContent(source, metadata, prepareResult);
    }

    @Override
    public <T> T redo(Function<Boolean, T> prepareResult) {
        requireOwnerThread();
        return defaultView.engine().redo(prepareResult);
    }

    @Override
    public void openPrepared(DocumentLoad loaded) {
        requireOwnerThread();
        defaultView.engine().openPrepared(loaded);
    }

    @Override
    public RecoveryCheckpoint prepareRecovery(ViewId viewId) {
        TabSession view = requireView(viewId);
        RecoverySnapshot.Prepared prepared = RecoverySnapshot.prepare(document.model(), view.state());
        return new RecoveryCapture(prepared);
    }

    private static final class RecoveryCapture implements RecoveryCheckpoint {
        private final RecoverySnapshot.Prepared prepared;
        private RecoveryCapture(RecoverySnapshot.Prepared prepared) { this.prepared = prepared; }
        @Override public RecoveryDocument materialize() { return prepared.materialize(); }
        @Override public RecoveryDocument materialize(StorageOperation operation) throws IOException {
            return prepared.materialize(operation);
        }
    }

    @Override
    public void restoreRecovery(ViewId viewId, RecoveryDocument checkpoint) {
        TabSession view = requireView(viewId);
        Objects.requireNonNull(checkpoint, "checkpoint");
        List<String> lines = dev.tuink.editor.document.ImmutableLineSources.sourceOfStrings(checkpoint.lines()) != null
            ? checkpoint.lines() : List.copyOf(checkpoint.lines());
        ViewportState viewport = view.state().viewport();
        if (viewport.topLine() >= lines.size()) {
            viewport = new ViewportState(Math.max(0, lines.size() - 1), 0,
                viewport.leftColumn(), viewport.leftVisualColumn());
        }
        RecoverySnapshot restored = new RecoverySnapshot(lines, position(checkpoint.caret()), viewport,
            position(checkpoint.anchor()), checkpoint.dirty(), checkpoint.currentResource(), checkpoint.saveDisposition(),
            checkpoint.fileMetadata(), checkpoint.fileBaseline(), checkpoint.createdAt());
        view.engine().restoreRecoverySnapshot(restored);
    }

    @Override
    public PreparedSave prepareSave() throws IOException {
        requireOwnerThread();
        EditorEngine engine = defaultView.engine();
        return new Save(engine, engine.prepareSave());
    }

    @Override
    public SavePreparation prepareSaveAsInput(DocumentResource resource, SaveDisposition disposition, boolean utf8)
        throws IOException {
        requireOwnerThread();
        EditorEngine engine = defaultView.engine();
        return new Preparation(engine, engine.prepareSaveAsInput(resource, disposition, utf8));
    }

    @Override
    public PreparedSave approveSaveAs(SaveTargetInspection inspection) throws IOException {
        return approveSaveAs(inspection, false);
    }

    @Override
    public PreparedSave approveSaveAs(SaveTargetInspection inspection, boolean replaceExternalChanges) throws IOException {
        requireOwnerThread();
        if (!(inspection instanceof Inspection captured) || captured.owner != this) {
            throw new IllegalArgumentException("Save inspection belongs to another document backend");
        }
        return new Save(captured.engine, captured.engine.approveSaveAs(captured.inspection, replaceExternalChanges));
    }

    @Override
    public void completeSaved(PreparedSave prepared, SavedDocument saved) {
        requireOwnerThread();
        if (!(prepared instanceof Save captured) || captured.owner != this) {
            throw new IllegalArgumentException("Prepared save belongs to another document backend");
        }
        captured.engine.completeSaved(captured.prepared, saved);
    }

    private TabSession requireView(ViewId viewId) {
        requireOwnerThread();
        TabSession view = views.get(Objects.requireNonNull(viewId, "viewId"));
        if (view == null) throw new IllegalArgumentException("View is not registered with this document backend");
        return view;
    }

    private void requireOwnerThread() {
        if (!isOwnerThread()) {
            throw new IllegalStateException("Document backend mutation requires its owner thread");
        }
        document.requireOwnerThread();
    }

    private static TextPosition position(Position value) {
        return value == null ? null : new TextPosition(value.line(), value.col());
    }

    private static Position position(TextPosition value) {
        return value == null ? null : new Position(value.line(), value.utf16Offset());
    }

    private final class Save implements PreparedSave {
        private final CoreDocumentBackend owner = CoreDocumentBackend.this;
        private final EditorEngine engine;
        private final EditorEngine.PreparedSave prepared;
        private Save(EditorEngine engine, EditorEngine.PreparedSave prepared) {
            this.engine = engine;
            this.prepared = prepared;
        }
        @Override public boolean enableConcurrentEdits() { return prepared.enableConcurrentEdits(); }
        @Override public SavedDocument write() throws IOException { return prepared.write(); }
        @Override public SavedDocument writeWithOperation(StorageOperation operation) throws IOException {
            return prepared.writeWithOperation(operation);
        }
    }

    private final class Preparation implements SavePreparation {
        private final EditorEngine engine;
        private final EditorEngine.SavePreparation preparation;
        private Preparation(EditorEngine engine, EditorEngine.SavePreparation preparation) {
            this.engine = engine;
            this.preparation = preparation;
        }
        @Override public SaveTargetInspection inspectTarget() throws IOException {
            return new Inspection(engine, preparation.inspectTarget());
        }
        @Override public SaveTargetInspection inspectTargetWithOperation(StorageOperation operation) throws IOException {
            return new Inspection(engine, preparation.inspectTargetWithOperation(operation));
        }
        @Override public SaveDisposition disposition() { return preparation.disposition(); }
    }

    private final class Inspection implements SaveTargetInspection {
        private final CoreDocumentBackend owner = CoreDocumentBackend.this;
        private final EditorEngine engine;
        private final EditorEngine.SaveTargetInspection inspection;
        private Inspection(EditorEngine engine, EditorEngine.SaveTargetInspection inspection) {
            this.engine = engine;
            this.inspection = inspection;
        }
        @Override public DocumentResource requestedResource() { return inspection.requestedResource(); }
        @Override public DocumentResource physicalResource() { return inspection.physicalResource(); }
        @Override public boolean exists() { return inspection.exists(); }
        @Override public boolean currentTarget() { return inspection.currentTarget(); }
    }
}
