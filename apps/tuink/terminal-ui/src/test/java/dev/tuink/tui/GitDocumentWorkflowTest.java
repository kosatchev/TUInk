package dev.tuink.tui;

import dev.tuink.workbench.jvm.git.GitDocumentWorkflow;
import dev.tuink.workbench.jvm.files.ExternalChangeController;
import dev.tuink.workbench.jvm.files.FileOperationWorkflow;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.workbench.git.GitWriteWorkflow;
import dev.tuink.workbench.git.RepositoryOperationSession;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.PublicationKind;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.project.git.*;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.flow.UiModalState;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitDocumentWorkflowTest {
    @TempDir Path root;
    private static final RepositorySnapshot.Head HEAD = new RepositorySnapshot.Head(
        RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0);

    private static final class Service implements RepositoryService {
        final RepositorySnapshot.Location location;
        final RepositorySnapshot.Entry entry = new RepositorySnapshot.Entry(
            new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)), null,
            RepositorySnapshot.Change.NONE, RepositorySnapshot.Change.MODIFIED, false, RepositorySnapshot.Submodule.NONE);
        RepositorySnapshot.Head head = HEAD;
        FileBaseline saved;
        RepositoryStage.Request prepared;
        String digest;
        Service(Path root) {
            String git = root.resolve(".git").toUri() + "/";
            location = new RepositorySnapshot.Location(root.toUri().toString(), git, git);
        }
        @Override public Result status(String folder, BooleanSupplier cancelled) {
            return new Ready(new RepositorySnapshot(location, head, List.of(entry), false));
        }
        @Override public RepositoryStage.Preparation prepareStage(RepositoryComparison.Request request,
            RepositoryStage.Action action, BooleanSupplier cancelled) {
            prepared = new RepositoryStage.Request(request,
                new RepositoryComparison.Version(head.objectId(), "index", digest == null ? saved.sha256() : digest, saved.byteSize()), action);
            return new RepositoryStage.Prepared(prepared);
        }
        RepositoryStage.Request selection() {
            return new RepositoryStage.Request(new RepositoryComparison.Request(location, HEAD, entry, RepositoryComparison.Kind.UNSTAGED),
                new RepositoryComparison.Version(HEAD.objectId(), "index", "old disk", 5));
        }
        RepositoryRestore.Request restore() {
            var selected = selection();
            return new RepositoryRestore.Request(selected.comparison(), selected.version(), RepositoryRestore.Source.INDEX,
                "b".repeat(40), "100644", RepositoryRestore.ExecuteBits.NONE);
        }
    }

    private final class Harness implements AutoCloseable, GitDocumentWorkflow.Host<WindowTab> {
        final EditorWindowFixture window;
        final Service service;
        final Queue<Runnable> tasks = new ArrayDeque<>();
        final DocumentIoController io = new DocumentIoController(Runnable::run);
        final ExternalChangeController external;
        final GitDocumentWorkflow<WindowTab> flow;
        final List<RepositoryWrite.Request> writes = new ArrayList<>(), resumed = new ArrayList<>();
        final List<Boolean> copies = new ArrayList<>();
        final List<String> warnings = new ArrayList<>(), notices = new ArrayList<>();
        final List<ExternalChangeController.Outcome> reloads = new ArrayList<>();
        boolean current = true, retired, writing;
        UiModalState modal = UiModalState.none();

        Harness() throws Exception {
            Files.writeString(root.resolve("file.txt"), "base\n");
            window = new EditorWindowFixture(root, "file.txt", false, List.of("base", ""));
            service = new Service(root);
            external = new ExternalChangeController(io, window.host.externalNotices, reloads::add, () -> {});
            flow = new GitDocumentWorkflow<>(service, io, external, this,
                new DocumentIoController(tasks::add));
        }
        public DocumentSaveSubject subject(WindowTab view) {
            return retired || !(view instanceof DocumentPresentation document) ? null : document.documentSubject(window.context);
        }
        public TerminalEditorApp.EditorTab source(DocumentId id) {
            return retired ? null : window.tabs.stream().filter(tab -> tab.documentSession().document().documentId().equals(id)).findFirst().orElse(null);
        }
        public boolean logSubject(DocumentSaveSubject subject) { return false; }
        public boolean liveSubject(DocumentSaveSubject subject) { return !retired; }
        public boolean current(RepositorySnapshot.Location location) { return current && service.location.equals(location); }
        public boolean disposed() { return false; }
        public boolean writesBusy() { return writing; }
        public boolean writeAvailable() { return !writing && flow.writeRefusal().isEmpty(); }
        public boolean modalOpen() { return !modal.isNone(); }
        public dev.tuink.editor.document.ViewId sourceView(DocumentId id) { var source = source(id); return source == null ? null : source.documentSession().viewId(); }
        public boolean dirty(DocumentSaveSubject subject) { var source = source(subject.documentId()); return subject.unsavedExternalChanges()
            || subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen && frozen.hasLocalEdits()
            || source != null && source.documentSession().document() == subject && source.state().isDirty(); }
        public long projectGeneration() { return window.ui.project.generation(); }
        public List<WindowTab> presentations() { return window.context.presentations(); }
        public WindowTab activePresentation() { return window.context.activePresentation(); }
        public boolean savePending(WindowTab view) { var state = view.uiState().modalState; return state.isSaveAs() || state.isSaveOverwriteConfirm() || state.isSaveUtf8Confirm(); }
        public boolean pickerOpen() { return false; }
        public List<FileOperationWorkflow.Binding> bindings() {
            var subject = window.active().documentSession().document();
            return List.of(new FileOperationWorkflow.Binding(subject, subject.binding()));
        }
        public void select(WindowTab presentation) { assertSame(window.selected(), presentation); }
        public void save(boolean copy) {
            copies.add(copy); modal = UiModalState.saveAs(); window.selected().uiState().modalState = modal;
        }
        public void write(RepositoryWrite.Request request) { writes.add(request); }
        public void resume(RepositoryWrite.Request request) { resumed.add(request); }
        public void beforeFileChanges() {}
        public void suspendExternalFiles() {}
        public void reloadNotice(DocumentSaveSubject subject, String message) { notices.add(message); }
        public void searchChanged() {}
        public void info(String message) { notices.add(message); }
        public void warning(String message) { warnings.add(message); }
        public void invalidate() {}

        DocumentIoCoordinator.Saved saved(Path target) {
            service.saved = FileBaseline.fromBytes(target, "saved\n".getBytes(StandardCharsets.UTF_8));
            var subject = window.active().documentSession().document();
            return new DocumentIoCoordinator.Saved(subject.documentId(), 1,
                new SavedDocument(JvmDocumentStorage.resource(target), subject.metadata(), service.saved, PublicationKind.ATOMIC_REPLACEMENT));
        }
        void dismissSave() { modal = UiModalState.none(); window.selected().uiState().modalState = modal; }
        @Override public void close() {
            flow.close(); external.close(); io.close(0);
            while (!tasks.isEmpty()) tasks.remove().run();
            window.close();
        }
    }

    private record Plan(RepositorySnapshot.Location location, AtomicInteger closed) implements RepositoryWrite.Request {
        public RepositorySnapshot.Head head() { return HEAD; }
        public String label() { return "Prepared operation"; }
        public String target() { return "file.txt"; }
        public void close() { closed.incrementAndGet(); }
    }

    @Test void stageUsesANewPreparationMatchingTheSaveReceiptAndLeavesTheBufferAndUndoAlone() throws Exception {
        try (var h = new Harness()) {
            h.window.event(new TextInput("draft "));
            var source = h.window.active(); var before = source.tabSession().model().snapshotLines();
            var selection = h.service.selection();
            h.flow.saveAndStage(selection);
            assertTrue(h.flow.saving()); assertEquals(List.of(false), h.copies);
            h.flow.saved(h.saved(h.window.document)); h.dismissSave();
            assertTrue(h.flow.preparingStage());
            h.tasks.remove().run(); h.flow.collect();
            assertEquals(List.of(h.service.prepared), h.writes);
            assertNotSame(selection, h.writes.getFirst());
            assertEquals(before, source.tabSession().model().snapshotLines());
            assertEquals(h.service.saved.sha256(), h.service.prepared.version().diskDigest());
            assertTrue(h.warnings.isEmpty());
        }
    }

    @Test void bytesChangedAfterSaveAreNeverStagedUsingTheEarlierReceipt() throws Exception {
        try (var h = new Harness()) {
            h.flow.saveAndStage(h.service.selection());
            h.flow.saved(h.saved(h.window.document)); h.service.digest = "c".repeat(64);
            h.tasks.remove().run(); h.flow.collect();
            assertTrue(h.writes.isEmpty());
            assertEquals(List.of("Saved file changed after Save; review before staging"), h.warnings);
        }
    }

    @Test void movedHeadRejectsPostSaveStagePreparation() throws Exception {
        try (var h = new Harness()) {
            h.flow.saveAndStage(h.service.selection()); h.flow.saved(h.saved(h.window.document));
            h.service.head = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "b".repeat(40), "", 0, 0);
            h.tasks.remove().run(); h.flow.collect();
            assertNull(h.service.prepared); assertTrue(h.writes.isEmpty());
            assertEquals(List.of("Repository changed after Save"), h.warnings);
        }
    }

    @Test void aRetiredOwnerCannotPublishAnAlreadyPreparedStage() throws Exception {
        try (var h = new Harness()) {
            h.flow.saveAndStage(h.service.selection()); h.flow.saved(h.saved(h.window.document));
            h.tasks.remove().run(); h.retired = true; h.flow.collect();
            assertTrue(h.writes.isEmpty()); assertTrue(h.warnings.isEmpty());
        }
    }

    @Test void saveCopyResumesTheOriginalOperationOnlyAfterItsSaveDialogCloses() throws Exception {
        try (var h = new Harness()) {
            h.window.event(new TextInput("draft "));
            var plan = new Plan(h.service.location, new AtomicInteger());
            h.flow.saveBeforeWrite(plan, true);
            assertEquals(List.of(true), h.copies);
            h.flow.saved(h.saved(root.resolve("copy.txt")));
            h.flow.settle(); assertTrue(h.resumed.isEmpty());
            h.dismissSave(); h.flow.settle();
            assertEquals(List.of(plan), h.resumed); assertEquals(0, plan.closed().get());
            assertFalse(h.flow.busy());
        }
    }

    @Test void changedRepositoryAndCancelledSaveReleaseTheReviewedOperationWithoutResumingIt() throws Exception {
        try (var h = new Harness()) {
            h.window.event(new TextInput("draft "));
            var invalid = new Plan(h.service.location, new AtomicInteger());
            h.flow.saveBeforeWrite(invalid, false); h.current = false;
            h.flow.saved(h.saved(h.window.document)); h.dismissSave(); h.flow.settle();
            assertEquals(1, invalid.closed().get()); assertTrue(h.resumed.isEmpty());
            h.current = true;
            var cancelled = new Plan(h.service.location, new AtomicInteger());
            h.flow.saveBeforeWrite(cancelled, false); h.dismissSave(); h.flow.settle();
            assertEquals(1, cancelled.closed().get()); assertTrue(h.resumed.isEmpty());
            assertTrue(h.notices.getLast().contains("cancelled"));
        }
    }

    @Test void cancellationAndShutdownDropAReadyStageBeforeItCanStartAWrite() throws Exception {
        try (var h = new Harness()) {
            h.flow.saveAndStage(h.service.selection()); h.flow.saved(h.saved(h.window.document));
            h.tasks.remove().run(); h.flow.cancelStagePreparation(); h.flow.collect();
            assertTrue(h.writes.isEmpty());
            h.dismissSave();
            h.flow.saveAndStage(h.service.selection()); h.flow.saved(h.saved(h.window.document));
            h.tasks.remove().run(); h.flow.close();
            assertTrue(h.writes.isEmpty());
        }
    }

    @Test void shutdownReleasesItsPendingOperationOnceAndIgnoresALateSaveReceipt() throws Exception {
        try (var h = new Harness()) {
            h.window.event(new TextInput("draft "));
            var plan = new Plan(h.service.location, new AtomicInteger());
            h.flow.saveBeforeWrite(plan, true); var receipt = h.saved(root.resolve("copy.txt"));
            h.flow.close(); h.flow.close(); h.flow.saved(receipt); h.dismissSave(); h.flow.settle();
            assertEquals(1, plan.closed().get()); assertTrue(h.resumed.isEmpty()); assertFalse(h.flow.busy());
        }
    }

    @Test void checkingAnUnknownRestoreCannotLeaveReloadsForTheNextWrite() throws Exception {
        var refreshes = new AtomicInteger();
        var service = new RepositoryService() {
            public Result status(String folder, BooleanSupplier cancelled) { throw new AssertionError(); }
            public RepositoryWrite.Result write(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor,
                                                BooleanSupplier stopped) {
                return RepositoryWrite.Result.unknown("Lost acknowledgement");
            }
            public RepositoryWrite.Result checkWrite(RepositoryWrite.Request request, String token) {
                return new RepositoryWrite.Result(RepositoryStage.Outcome.APPLIED, null, "receipt",
                    "Applied", "", false, true, List.of());
            }
        };
        try (var h = new Harness(); var journal = new RepositoryOperationSession(() -> {});
             var writes = new GitWriteWorkflow(service, journal, new DocumentIoController(Runnable::run),
                 () -> {}, () -> true, (run, receipt) -> h.flow.written(run.operation(), refreshes::incrementAndGet))) {
            var first = h.service.restore();
            assertTrue(h.flow.prepareWrite(first));
            var run = journal.start(first, 1024);
            writes.write(run);
            writes.collect();
            assertTrue(journal.view().canCheck());
            assertTrue(h.io.collect());
            h.flow.settle();
            assertFalse(h.flow.changingFiles());
            assertEquals(1, h.reloads.size());

            h.window.event(new TextInput("after restore "));
            var edited = h.window.active().tabSession().model().snapshotLines();
            assertTrue(writes.check(run.id()));
            writes.collect();
            assertEquals(RepositoryStage.Outcome.APPLIED, run.receipt().outcome());
            assertFalse(h.io.busy());
            assertEquals(edited, h.window.active().tabSession().model().snapshotLines());
            h.window.command(dev.tuink.tui.command.TuinkCommand.EDIT_UNDO);

            var next = h.service.restore();
            assertTrue(h.flow.prepareWrite(next));
            writes.write(journal.start(next, 1024));
            writes.collect();
            assertTrue(h.io.collect());
            h.flow.settle();
            assertFalse(h.io.busy(), "A read-only check must not enqueue a second reload");
            assertFalse(h.flow.changingFiles());
            assertEquals(2, h.reloads.size());
            assertEquals(2, refreshes.get());
        }
    }

    @Test void onlyThePreparedRequestCanStartReconciliationAndOnlyOnce() throws Exception {
        try (var h = new Harness()) {
            var request = h.service.restore();
            var other = h.service.restore();
            assertEquals(request, other);
            assertNotSame(request, other);
            assertTrue(h.flow.prepareWrite(request));
            assertFalse(h.flow.prepareWrite(other));
            h.flow.written(other, () -> fail("A different operation has no authority over this write"));
            assertFalse(h.io.busy());
            h.flow.written(request, () -> {});
            assertTrue(h.io.busy());
            h.flow.written(request, () -> fail("Recheck while already reloading"));
            assertTrue(h.io.collect());
            h.flow.settle();
            assertEquals(1, h.reloads.size());
            assertFalse(h.flow.changingFiles());
        }
    }

    @Test void postWriteReloadPreservesNewEditsAndSkipsABindingReplacedWhileTheWriteWasRunning() throws Exception {
        try (var h = new Harness()) {
            var restore = h.service.restore();
            assertTrue(h.flow.prepareWrite(restore));
            h.window.event(new TextInput("draft "));
            var text = h.window.active().tabSession().model().snapshotLines();
            h.flow.written(restore, () -> {});
            assertTrue(h.reloads.isEmpty()); assertFalse(h.io.busy());
            assertTrue(h.notices.getLast().contains("unsaved text kept"));
            assertEquals(text, h.window.active().tabSession().model().snapshotLines());
            h.window.command(dev.tuink.tui.command.TuinkCommand.EDIT_UNDO);
            assertTrue(h.flow.prepareWrite(restore)); h.writing = true;
            h.flow.written(restore, () -> {});
            var subject = h.window.active().documentSession().document();
            assertTrue(subject.relocateResource(subject.binding(), ResourceBinding.unbound()));
            h.writing = false; h.flow.settle();
            assertTrue(h.reloads.isEmpty()); assertFalse(h.io.busy()); assertFalse(h.flow.changingFiles());
        }
    }
}
