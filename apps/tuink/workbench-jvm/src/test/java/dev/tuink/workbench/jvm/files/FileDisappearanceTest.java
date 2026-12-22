package dev.tuink.workbench.jvm.files;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FileDisappearanceTest implements ExternalDocumentWorkflow.Host {
    @TempDir Path directory;
    private final Queue worker = new Queue();
    private final DocumentIoController io = new DocumentIoController(worker);
    private final ExternalDocumentNotices notices = new ExternalDocumentNotices();
    private final ExternalDocumentWorkflow workflow = new ExternalDocumentWorkflow(notices, this);
    private final ExternalChangeController changes = new ExternalChangeController(io, notices, workflow::accept, () -> {});
    private final ResourcePresenceObserver presence = new ResourcePresenceObserver(worker, false,
        path -> Files.readAttributes(path, BasicFileAttributes.class), this::blocked);
    private final ExternalFileObserver content = new ExternalFileObserver(worker, false,
        (resource, mode) -> resource.storage().load(resource, mode, false), this::blocked, System::nanoTime);
    private final List<DocumentSaveSubject> open = new ArrayList<>();
    private final List<FileOperationWorkflow.Binding> removed = new ArrayList<>();
    private boolean log, reconciling;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replacementAtTheSamePathBeforePublicationKeepsTheOriginalBinding(boolean contentCheck) throws Exception {
        Path path = directory.resolve("file.txt");
        var subject = open(path);
        var original = subject.binding();
        Files.delete(path);
        if (contentCheck) content.schedule(subject);
        else presence.schedule(subject);
        worker.finishNext();
        Files.writeString(path, "replacement");
        collect();
        assertTrue(removed.isEmpty());
        worker.finishNext();
        collect();
        assertTrue(removed.isEmpty());
        assertEquals(original, subject.binding());

        content.schedule(subject);
        worker.finishNext();
        collect();
        assertTrue(notices.visible(subject.documentId()), "The replacement is an external edit");
        assertEquals(List.of("original"), subject.source().text().lines());
    }

    @Test void simultaneousMissesDetachOnlyTheOriginalDocumentAfterSwitchingTabs() throws Exception {
        Path path = directory.resolve("first.txt");
        var first = open(path);
        var original = first.binding();
        var second = open(directory.resolve("second.txt"));
        var otherBinding = second.binding();
        Files.writeString(path, "changed");
        content.schedule(first);
        worker.finishNext();
        collect();
        assertTrue(notices.visible(first.documentId()));

        Files.delete(path);
        presence.schedule(first);
        content.schedule(first);
        worker.finishNext();
        worker.finishNext();
        collect();
        assertEquals(1, worker.tasks.size(), "Both observers share one confirmation");
        presence.schedule(second);
        content.schedule(second);
        worker.finishNext();
        collect();
        worker.finishNext();
        worker.finishNext();
        collect();
        assertTrue(worker.tasks.isEmpty());
        assertEquals(List.of(new FileOperationWorkflow.Binding(first, original)), removed);
        assertFalse(notices.visible(first.documentId()));
        assertNull(first.binding().resource());
        assertEquals(List.of("original"), first.source().text().lines());
        assertTrue(first.unsavedExternalChanges());
        assertEquals(otherBinding, second.binding());
    }

    @Test void aCompletedConfirmationCannotCrossABindingRoundTripOrAClosedDocument() throws Exception {
        Path path = directory.resolve("closed.txt");
        var subject = open(path);
        var binding = subject.binding();
        Files.delete(path);
        finishConfirmation(subject);
        assertTrue(subject.relocateResource(binding, ResourceBinding.unbound()));
        assertTrue(subject.relocateResource(ResourceBinding.unbound(), binding));
        collect();
        assertEquals(binding, subject.binding());
        finishConfirmation(subject);
        open.remove(subject);
        var replacement = open(path);
        collect();
        assertEquals(binding, subject.binding());
        assertNotNull(replacement.binding().resource());
        assertTrue(removed.isEmpty());
    }

    @Test void aLogReaderOwnsItsPathEvenWhenAnEarlierCheckHasFinished() throws Exception {
        Path path = directory.resolve("followed.log");
        var subject = open(path);
        Files.delete(path);
        finishConfirmation(subject);
        log = true;
        collect();
        assertTrue(changes.start(subject, null, false));
        worker.finishNext();
        assertTrue(io.collect());
        assertTrue(removed.isEmpty());
        assertNotNull(subject.binding().resource());
        log = false;
        workflow.retainMissingLog(subject, path);
        assertNull(subject.binding().resource());
        assertEquals(1, removed.size());
    }

    @Test void checkingAnIntentionalNewTargetDoesNotReportDeletion() throws Exception {
        var subject = open(directory.resolve("source.txt"));
        var target = new ResourceBinding(JvmDocumentStorage.resource(directory.resolve("new.txt")),
            SaveDisposition.CREATE_NEW, null);
        assertTrue(subject.relocateResource(subject.binding(), target));
        presence.schedule(subject);
        content.schedule(subject);
        assertTrue(worker.tasks.isEmpty());
        assertTrue(changes.start(subject, null, false));
        worker.finishNext();
        assertTrue(io.collect());
        assertEquals(target, subject.binding());
        assertTrue(removed.isEmpty());
    }

    @Test void cancellingACompletedReadDoesNotBlockTheFinalGitReconciliation() throws Exception {
        Path path = directory.resolve("removed.txt");
        var subject = open(path);
        Files.delete(path);
        assertTrue(changes.start(subject, null, false));
        worker.finishNext();
        changes.close();
        assertFalse(io.collect());
        assertTrue(removed.isEmpty());

        reconciling = true;
        assertTrue(changes.start(subject, null, false));
        worker.finishNext();
        assertTrue(io.collect());
        assertNull(subject.binding().resource());
        assertEquals(1, removed.size());
        assertTrue(worker.tasks.isEmpty());
    }

    private FrozenDocumentSession open(Path path) throws Exception {
        var resource = JvmDocumentStorage.resource(Files.writeString(path, "original"));
        var load = resource.storage().load(resource, DocumentOpenMode.DETECT, false);
        var subject = FrozenDocumentSession.create(new FrozenDocumentSource(
            new DocumentSnapshot(new DocumentId(path.toString()), 0, load.lines()), load.metadata(),
            new ResourceBinding(resource, load.disposition(), load.baseline()), DocumentOpenMode.DETECT));
        open.add(subject);
        return subject;
    }

    private void finishConfirmation(DocumentSaveSubject subject) {
        presence.schedule(subject);
        worker.finishNext();
        collect();
        worker.finishNext();
    }

    private boolean blocked() { return io.busy() || reconciling; }
    private void collect() { workflow.collect(presence, content, changes); }
    public boolean disposed() { return false; }
    public boolean live(DocumentSaveSubject subject) { return open.contains(subject); }
    public boolean followingLog(DocumentSaveSubject subject) { return log; }
    public boolean autoReload() { return false; }
    public DocumentId competingEditor(DocumentSaveSubject subject, FileBaseline target) { return null; }
    public void updated(DocumentSaveSubject subject, boolean automatic) { fail("Unexpected reload"); }
    public void status(DocumentSaveSubject subject, String message, boolean error) { fail(message); }
    public void invalidate() {}
    public void detached(FileOperationWorkflow.Binding binding, Path path) {
        assertEquals(JvmDocumentStorage.pathOf(binding.expected().resource()), path);
        assertNull(binding.subject().binding().resource());
        removed.add(binding);
    }

    private static final class Queue implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        public void execute(Runnable task) { tasks.addLast(task); }
        void finishNext() { tasks.removeFirst().run(); }
    }
}
