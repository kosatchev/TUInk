package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.backend.PreparedDocumentEdit;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.LineEndingPolicy;
import dev.tuink.editor.format.PreparedFormatChange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.verification.MemoryDocumentStorage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PreparedDocumentEditTest {
    @Test
    void detachedAndImmediateReplacementsShareTheLastProcessedBoundary() throws Exception {
        Fixture fixture = fixture(false);
        SearchOptions regex = new SearchOptions(false, SearchOptions.MatchMode.REGEX);
        DocumentCommand.Search command = new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE, "$", "!", regex);
        assertTrue(ownerRetry(() -> fixture.engine.replaceCurrentOrNext("$", "!", regex)));
        for (int i = 0; i < 2; i++) {
            PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), command);
            PreparedDocumentEdit.Completion done = worker(() -> work.perform(StorageOperation.untracked()));
            assertTrue(fixture.backend.acceptDocumentEdit(work, done).textChanged());
        }
        assertTrue(ownerRetry(() -> fixture.engine.replaceCurrentOrNext("$", "!", regex)));
        for (int i = 0; i < 4; i++) {
            int line = i;
            assertEquals("row " + i + "!", ownerRetry(() -> fixture.model.getLine(line)));
        }
    }

    @Test
    void formatValidationReadsColdSourceOnWorkerAndPublishesMetadataWithoutOwnerPageReads() throws Exception {
        Fixture fixture = fixture(false);
        PreparedFormatChange work = fixture.engine.prepareFormatChange(new DocumentFormatSpec(null, LineEndingPolicy.CRLF));
        fixture.source.evict();
        PreparedFormatChange.Validation validation = worker(() -> work.perform(StorageOperation.untracked()));
        fixture.source.evict();
        int reads = fixture.source.loads.get();
        assertTrue(fixture.backend.execute(target(fixture), new DocumentCommand.SetDocumentFormat(work, validation)).performed());
        assertEquals(reads, fixture.source.loads.get());
        assertEquals("\r\n", fixture.model.fileMetadata().defaultLineSeparator());
        assertTrue(fixture.model.fileMetadata().lineSeparators().stream().allMatch("\r\n"::equals));
    }

    @Test
    void detachedSearchProjectsEveryAttachedViewWithoutOwnerPageReads() throws Exception {
        Fixture fixture = fixture(false);
        TabSession second = fixture.engine.document().attach(LogicalEditorTextLayout::new, new EditorClipboard());
        second.state().setCursor(new Position(17, 6));
        second.state().setSelectionAnchor(new Position(1800, 6));
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture),
            new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE_ALL, "needle", "", SearchOptions.DEFAULT));
        PreparedDocumentEdit.Completion completion = worker(() -> work.perform(StorageOperation.untracked()));
        fixture.source.evict();
        int reads = fixture.source.loads.get();
        assertTrue(fixture.backend.acceptDocumentEdit(work, completion).textChanged());
        assertEquals(reads, fixture.source.loads.get());
        assertEquals(new Position(17, 0), second.state().getCursor());
        assertEquals(new Position(1800, 0), second.state().getSelectionAnchor());
    }

    @Test
    void movingAnotherAttachedViewRejectsItsStaleDetachedProjection() throws Exception {
        Fixture fixture = fixture(false);
        TabSession second = fixture.engine.document().attach(LogicalEditorTextLayout::new, new EditorClipboard());
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        PreparedDocumentEdit.Completion completion = worker(() -> work.perform(StorageOperation.untracked()));
        second.state().setCursor(new Position(17, 0));
        assertThrows(IllegalStateException.class, () -> fixture.backend.acceptDocumentEdit(work, completion));
        assertEquals(0, fixture.model.revision());
        assertEquals(new Position(0, 0), fixture.state.getCursor());
        assertEquals(new Position(17, 0), second.state().getCursor());
        assertTrue(fixture.engine.document().history.undoStack.isEmpty());
    }

    @Test
    void identicalExternalRootsAreComparedOnWorkerAndAcceptedWithoutDuplicateUndo() throws Exception {
        Fixture fixture = fixture(false);
        MemoryDocumentStorage storage = new MemoryDocumentStorage();
        fixture.engine.openPrepared(cachedLoad(storage, fixture.source));
        long revision = fixture.model.revision();
        OneLineCache disk = new OneLineCache();
        DocumentLoad loaded = cachedLoad(storage, disk);
        PreparedExternalDocument work = fixture.backend.prepareExternal(fixture.engine.resourceBinding());
        PreparedExternalDocument.Comparison comparison = worker(() -> work.compare(loaded, StorageOperation.untracked()));
        assertTrue(comparison.eligible());
        assertFalse(comparison.changed());
        assertTrue(disk.loads.get() >= disk.lineCount(), "Distinct sources must be compared beyond their tiny caches");
        disk.evict(); fixture.source.evict();
        int reads = fixture.source.loads.get() + disk.loads.get();
        assertTrue(fixture.backend.acceptExternal(work, comparison, true));
        assertEquals(reads, fixture.source.loads.get() + disk.loads.get());
        assertEquals(revision, fixture.model.revision());
        assertFalse(fixture.state.isDirty());
        assertEquals(loaded.baseline(), fixture.model.fileBaseline());
        assertTrue(fixture.engine.document().history.undoStack.isEmpty());
        assertFalse(fixture.backend.acceptExternal(work, comparison, true));
    }

    @Test
    void externalUpdatePublishesOneUndoStepAndKeepsTheAcceptedDiskVersionOnUndo() throws Exception {
        Fixture fixture = fixture(false);
        MemoryDocumentStorage storage = new MemoryDocumentStorage();
        fixture.engine.openPrepared(cachedLoad(storage, fixture.source));
        OneLineCache disk = new OneLineCache("x");
        DocumentLoad loaded = cachedLoad(storage, disk);
        PreparedExternalDocument work = fixture.backend.prepareExternal(fixture.engine.resourceBinding());
        PreparedExternalDocument.Comparison comparison = worker(() -> work.compare(loaded, StorageOperation.untracked()));
        assertTrue(comparison.changed());
        fixture.source.evict(); disk.evict();
        int reads = fixture.source.loads.get() + disk.loads.get();
        assertTrue(fixture.backend.acceptExternal(work, comparison, true));
        assertEquals(reads, fixture.source.loads.get() + disk.loads.get());
        assertEquals("x", ownerRetry(() -> fixture.model.getLine(17)));
        assertTrue(ownerRetry(fixture.engine::undo).booleanValue());
        assertEquals("needle", ownerRetry(() -> fixture.model.getLine(17)));
        assertEquals(loaded.baseline(), fixture.model.fileBaseline());
        assertTrue(fixture.state.isDirty());
        assertTrue(fixture.engine.document().history.undoStack.isEmpty());
    }

    @Test
    void externalUpdateProjectsDistantViewsAndRejectsForeignOrStaleProofs() throws Exception {
        Fixture fixture = fixture(false);
        MemoryDocumentStorage storage = new MemoryDocumentStorage();
        fixture.engine.openPrepared(cachedLoad(storage, fixture.source));
        TabSession second = fixture.engine.document().attach(LogicalEditorTextLayout::new, new EditorClipboard());
        second.state().setCursor(new Position(17, 6));
        second.state().setSelectionAnchor(new Position(1800, 6));
        OneLineCache disk = new OneLineCache("x");
        DocumentLoad loaded = cachedLoad(storage, disk);
        PreparedExternalDocument work = fixture.backend.prepareExternal(fixture.engine.resourceBinding());
        PreparedExternalDocument.Comparison comparison = worker(() -> work.compare(loaded, StorageOperation.untracked()));
        Fixture foreign = fixture(false);
        assertThrows(IllegalArgumentException.class, () -> foreign.backend.acceptExternal(work, comparison, true));
        second.state().setCursor(new Position(17, 0));
        assertFalse(fixture.backend.acceptExternal(work, comparison, true));
        second.state().setCursor(new Position(17, 6));
        fixture.source.evict(); disk.evict();
        int reads = fixture.source.loads.get() + disk.loads.get();
        assertTrue(fixture.backend.acceptExternal(work, comparison, true));
        assertEquals(reads, fixture.source.loads.get() + disk.loads.get());
        assertEquals(new Position(17, 1), second.state().getCursor());
        assertEquals(new Position(1800, 1), second.state().getSelectionAnchor());
    }

    @Test
    void recoveryPositionValidationDoesNotPingPongBetweenTwoEvictingPages() throws Exception {
        OneLineCache source = new OneLineCache();
        RecoverySnapshot snapshot = worker(() -> RecoverySnapshot.fromSourceForRead(source,
            new Position(17, 6), new ViewportState(0, 0, 0, 0), new Position(1800, 6), true,
            null, SaveDisposition.CREATE_NEW, DocumentFileMetadata.newDocument(source.lineCount()),
            null, Instant.now(), StorageOperation.untracked()));
        assertEquals(2, source.loads.get());
        source.evict();
        assertEquals("needle", snapshot.lines().get(17));
        assertEquals("needle", snapshot.lines().get(1800));
        assertEquals(2, source.loads.get(), "Captured position lines must survive eviction independently");
        assertSame(source, snapshot.source().spans().get(0).source());
    }

    @Test
    void nextAndPreviousSearchCrossAOneLineCacheWithoutOwnerReadsOrUndo() throws Exception {
        Fixture fixture = fixture(false);
        PreparedDocumentEdit next = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.NEXT));
        PreparedDocumentEdit.Completion first = worker(() -> next.perform(StorageOperation.untracked()));
        assertFalse(first.textChanged());
        fixture.source.evict();
        int loads = fixture.source.loads.get();
        DocumentCommandResult.Applied accepted = fixture.backend.acceptDocumentEdit(next, first);
        assertTrue(accepted.performed());
        assertTrue(accepted.viewChanged());
        assertEquals(new Position(17, 6), fixture.state.getCursor());
        assertEquals(new Position(17, 0), fixture.state.getSelectionAnchor());
        assertEquals(loads, fixture.source.loads.get(), "Accepting a view must not perform storage reads");
        assertFalse(fixture.engine.undo());

        PreparedDocumentEdit later = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.NEXT));
        fixture.backend.acceptDocumentEdit(later, worker(() -> later.perform(StorageOperation.untracked())));
        assertEquals(new Position(1800, 6), fixture.state.getCursor());
        PreparedDocumentEdit previous = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.PREVIOUS));
        fixture.backend.acceptDocumentEdit(previous, worker(() -> previous.perform(StorageOperation.untracked())));
        assertEquals(new Position(17, 6), fixture.state.getCursor());
        assertFalse(fixture.engine.undo());
    }

    @Test
    void replaceAllPublishesOneRootAndUndoWithoutRetainingTheWorkerReadContext() throws Exception {
        Fixture fixture = fixture(false);
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        PreparedDocumentEdit.Completion completed = worker(() -> work.perform(StorageOperation.untracked()));
        assertEquals(2, completed.affectedCount());
        fixture.source.evict();
        int loads = fixture.source.loads.get();
        DocumentCommandResult.Applied accepted = fixture.backend.acceptDocumentEdit(work, completed);
        assertTrue(accepted.textChanged());
        assertEquals(2, accepted.affectedCount());
        assertEquals(loads, fixture.source.loads.get());
        assertEquals("changed", fixture.model.getLine(17));
        assertEquals("changed", fixture.model.getLine(1800));
        assertTrue(ownerRetry(fixture.engine::undo).booleanValue());
        assertEquals("needle", ownerRetry(() -> fixture.model.getLine(17)));
        assertFalse(fixture.state.isDirty());
        assertFalse(fixture.engine.undo(), "One prepared Replace All must add only one history step");
        assertTrue(ownerRetry(fixture.engine::redo).booleanValue());
        assertEquals("changed", fixture.model.getLine(17));
        assertTrue(fixture.source.loads.get() - loads < 10, "History replay traversed the original document");
        assertThrows(IllegalStateException.class, () -> fixture.backend.acceptDocumentEdit(work, completed));
    }

    @Test
    void deletingMatchesWithAnUnchangedCaretCanCompareColdBoundaryPiecesOnTheWorker() throws Exception {
        Fixture fixture = fixture(false);
        fixture.state.setCursor(new Position(17, 0));
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture),
            new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE_ALL, "needle", "", SearchOptions.DEFAULT));
        PreparedDocumentEdit.Completion completed = worker(() -> work.perform(StorageOperation.untracked()));
        fixture.source.evict();
        int loads = fixture.source.loads.get();
        assertTrue(fixture.backend.acceptDocumentEdit(work, completed).textChanged());
        assertEquals(loads, fixture.source.loads.get());
        assertEquals("", fixture.model.getLine(17));
        assertEquals(new Position(17, 0), fixture.state.getCursor());
    }

    @Test
    void replaceUndoRestoresTheSameSyntheticMatchSelectionAsImmediateReplace() throws Exception {
        Fixture fixture = fixture(false);
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE));
        fixture.backend.acceptDocumentEdit(work, worker(() -> work.perform(StorageOperation.untracked())));
        assertEquals("changed", fixture.model.getLine(17));
        assertTrue(ownerRetry(fixture.engine::undo).booleanValue());
        assertEquals(new Position(17, 6), fixture.state.getCursor());
        assertEquals(new Position(17, 0), fixture.state.getSelectionAnchor());
    }

    @Test
    void noOpReplacementKeepsTextRevisionAndHistory() throws Exception {
        Fixture fixture = fixture(false);
        DocumentCommand command = new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE_ALL,
            "needle", "needle", SearchOptions.DEFAULT);
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), command);
        long revision = fixture.model.revision();
        DocumentCommandResult.Applied accepted = fixture.backend.acceptDocumentEdit(work,
            worker(() -> work.perform(StorageOperation.untracked())));
        assertTrue(accepted.performed());
        assertFalse(accepted.textChanged());
        assertEquals(2, accepted.affectedCount());
        assertEquals(revision, fixture.model.revision());
        assertFalse(fixture.engine.undo());
    }

    @Test
    void staleAndForeignResultsCannotMutateAnOwner() throws Exception {
        Fixture fixture = fixture(false);
        PreparedDocumentEdit stale = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        PreparedDocumentEdit.Completion result = worker(() -> stale.perform(StorageOperation.untracked()));
        ownerRetry(() -> { fixture.engine.insertInput("X"); return true; });
        long revision = fixture.model.revision();
        assertThrows(IllegalStateException.class, () -> fixture.backend.acceptDocumentEdit(stale, result));
        assertEquals(revision, fixture.model.revision());
        assertEquals("Xrow 0", fixture.model.getLine(0));

        Fixture other = fixture(false);
        PreparedDocumentEdit foreign = other.backend.prepareDocumentEdit(target(other), search(DocumentCommand.SearchAction.REPLACE_ALL));
        PreparedDocumentEdit.Completion foreignResult = worker(() -> foreign.perform(StorageOperation.untracked()));
        assertThrows(IllegalArgumentException.class, () -> fixture.backend.acceptDocumentEdit(foreign, foreignResult));
        assertThrows(IllegalArgumentException.class, () -> fixture.backend.acceptDocumentEdit(stale, foreignResult));
    }

    @Test
    void cancellationBeforeWorkAndBeforeAcceptanceKeepsOwnerUntouched() throws Exception {
        Fixture fixture = fixture(false);
        PreparedDocumentEdit cancelled = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        StorageOperation beforeWork = StorageOperation.untracked();
        beforeWork.requestCancellation();
        assertThrows(IOException.class, () -> worker(() -> cancelled.perform(beforeWork)));

        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        StorageOperation beforeAccept = StorageOperation.untracked();
        PreparedDocumentEdit.Completion result = worker(() -> work.perform(beforeAccept));
        assertTrue(beforeAccept.requestCancellation());
        assertTrue(result.cancelled());
        assertThrows(java.util.concurrent.CancellationException.class,
            () -> fixture.backend.acceptDocumentEdit(work, result));
        assertEquals(0, fixture.model.revision());
        assertEquals(new Position(0, 0), fixture.state.getCursor());
        assertFalse(fixture.engine.undo());
    }

    @Test
    void mandatoryOwnerResultFailureRollsBackAndDoesNotConsumeTheCompletion() throws Exception {
        Fixture fixture = fixture(true);
        PreparedDocumentEdit work = fixture.backend.prepareDocumentEdit(target(fixture), search(DocumentCommand.SearchAction.REPLACE_ALL));
        StorageOperation operation = StorageOperation.untracked();
        PreparedDocumentEdit.Completion result = worker(() -> work.perform(operation));
        assertEquals(StorageOperation.Phase.STAGING, operation.snapshot().phase());
        assertTrue(operation.snapshot().completedBytes() > 0);
        ((FaultEngine) fixture.engine).fail = true;
        assertThrows(DocumentEditLimitException.class, () -> fixture.backend.acceptDocumentEdit(work, result));
        assertEquals(0, fixture.model.revision());
        assertEquals(new Position(0, 0), fixture.state.getCursor());
        assertFalse(operation.publishing());
        assertTrue(fixture.engine.document().history.undoStack.isEmpty());
        ((FaultEngine) fixture.engine).fail = false;
        assertTrue(fixture.backend.acceptDocumentEdit(work, result).textChanged());
        assertEquals("changed", fixture.model.getLine(17));
    }

    private static DocumentCommand search(DocumentCommand.SearchAction action) {
        return new DocumentCommand.Search(action, "needle", "changed", SearchOptions.DEFAULT);
    }

    private static DocumentLoad cachedLoad(MemoryDocumentStorage storage, OneLineCache source) throws Exception {
        StringBuilder content = new StringBuilder();
        for (int line = 0; line < source.lineCount(); line++) {
            if (line > 0) content.append('\n');
            content.append(source.value(line));
        }
        storage.put("paged.txt", content.toString().getBytes(StandardCharsets.UTF_8));
        DocumentLoad loaded = storage.load(storage.resource("paged.txt"), DocumentOpenMode.DETECT, false);
        return DocumentLoad.fromSource(loaded.resource(), source, loaded.metadata(), loaded.baseline(), loaded.disposition());
    }

    private static DocumentCommandTarget target(Fixture fixture) {
        return new DocumentCommandTarget(fixture.backend.documentId(), fixture.backend.defaultViewId(),
            fixture.model.revision(), fixture.engine.recoveryRevision(), fixture.engine.navigationRevision());
    }

    private static Fixture fixture(boolean fault) throws Exception {
        OneLineCache source = new OneLineCache();
        worker(() -> source.readLine(0, StorageOperation.untracked()));
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        EditorState state = new EditorState();
        EditorTextLayout layout = new LogicalEditorTextLayout(model);
        EditorEngine engine = fault ? new FaultEngine(model, state, layout) : new EditorEngine(model, state, layout);
        engine.setGutterDiffMode(GutterDiffMode.DISABLED);
        CoreDocumentBackend backend = CoreDocumentBackend.adopt(new DocumentId("prepared"),
            new TabSession(model, state, layout, engine));
        return new Fixture(source, model, state, engine, backend);
    }

    private static <T> T worker(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Thread thread = new Thread(task, "detached-document-test");
        thread.start();
        try { return task.get(30, TimeUnit.SECONDS); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof Exception exception) throw exception;
            if (failed.getCause() instanceof Error error) throw error;
            throw failed;
        } finally { thread.interrupt(); }
    }

    private static <T> T ownerRetry(java.util.function.Supplier<T> action) throws Exception {
        for (int retry = 0; retry < 10; retry++) {
            try { return action.get(); }
            catch (TextReadPendingException pending) {
                worker(() -> { pending.work().read(StorageOperation.untracked()); return null; });
            }
        }
        throw new AssertionError("Owner action did not converge after resident-range preparation");
    }

    private static final class OneLineCache implements ImmutableLineSource {
        private volatile int resident = -1;
        private final String needle;
        final AtomicInteger loads = new AtomicInteger();
        OneLineCache() { this("needle"); }
        OneLineCache(String needle) { this.needle = needle; }
        @Override public int lineCount() { return 2_000; }
        @Override public ImmutableText lineText(int line) {
            Objects.checkIndex(line, lineCount());
            if (resident != line) throw new TextReadPendingException(operation -> {
                operation.checkCancelled(); loads.incrementAndGet(); resident = line;
            });
            return ImmutableText.of(value(line));
        }
        String value(int line) { return line == 17 || line == 1800 ? needle : "row " + line; }
        void evict() { resident = -1; }
    }

    private static final class FaultEngine extends EditorEngine {
        boolean fail;
        FaultEngine(TextModel model, EditorState state, EditorTextLayout layout) { super(model, state, layout); }
        @Override protected DocumentCommandResult.Applied prepareCommandResult(DocumentCommandTarget target,
            long revision, boolean textChanged, boolean viewChanged, boolean performed, int affectedCount,
            DocumentCommandResult.CommentAction action) {
            if (fail) throw new OutOfMemoryError("Mandatory result allocation failed");
            return super.prepareCommandResult(target, revision, textChanged, viewChanged, performed, affectedCount, action);
        }
    }

    private record Fixture(OneLineCache source, TextModel model, EditorState state, EditorEngine engine,
                           CoreDocumentBackend backend) {}
}
