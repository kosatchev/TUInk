package dev.tuink.workbench.jvm.git;

import dev.tuink.workbench.jvm.files.ExternalChangeController;
import dev.tuink.workbench.jvm.files.FileOperationWorkflow;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.project.git.*;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Owns Save-before-Git continuations and reconciliation of saved files with open documents. */
public final class GitDocumentWorkflow<P> implements AutoCloseable {
    public interface Host<P> {
        DocumentSaveSubject subject(P presentation);
        P source(DocumentId document);
        ViewId sourceView(DocumentId document);
        boolean dirty(DocumentSaveSubject subject);
        long projectGeneration();
        List<P> presentations();
        P activePresentation();
        boolean savePending(P presentation);
        boolean logSubject(DocumentSaveSubject subject);
        boolean liveSubject(DocumentSaveSubject subject);
        boolean current(RepositorySnapshot.Location location);
        boolean disposed();
        boolean writesBusy();
        boolean writeAvailable();
        boolean modalOpen();
        boolean pickerOpen();
        List<FileOperationWorkflow.Binding> bindings();
        void select(P presentation);
        void save(boolean copy);
        void write(RepositoryWrite.Request request);
        void resume(RepositoryWrite.Request request);
        void beforeFileChanges();
        void suspendExternalFiles();
        void reloadNotice(DocumentSaveSubject subject, String message);
        void searchChanged();
        void info(String message);
        void warning(String message);
        void invalidate();
    }

    private record StageSave(RepositoryStage.Request request, DocumentId document, long project) {}
    private record WriteSave(RepositoryWrite.Request request, DocumentId document, long project) {}
    private sealed interface FileChange {}
    private record Writing(RepositoryWrite.Request request) implements FileChange {}
    private record Reloading(ArrayDeque<FileOperationWorkflow.Binding> remaining) implements FileChange {}

    private final RepositoryService service;
    private final DocumentIoController fileIo;
    private final ExternalChangeController externalChanges;
    private final DocumentIoController stagePreparation;
    private final Host<P> host;
    private FileChange fileChange;
    private StageSave stageSave;
    private WriteSave writeSave;
    private RepositoryWrite.Request resumeAfterSave;
    private boolean closed;

    public GitDocumentWorkflow(RepositoryService service,
        DocumentIoController fileIo, ExternalChangeController externalChanges, Host<P> host) {
        this(service, fileIo, externalChanges, host, new DocumentIoController());
    }

    public GitDocumentWorkflow(RepositoryService service,
        DocumentIoController fileIo, ExternalChangeController externalChanges, Host<P> host, DocumentIoController stagePreparation) {
        this.service = service; this.fileIo = fileIo;
        this.externalChanges = externalChanges; this.host = host; this.stagePreparation = stagePreparation;
    }

    public boolean ready() { return stagePreparation.ready(); }
    public void collect() { stagePreparation.collect(); }
    public boolean changingFiles() { return fileChange != null; }
    public boolean preparingStage() { return stagePreparation.busy(); }
    public boolean saving() { return stageSave != null || writeSave != null; }
    public boolean busy() { return saving() || preparingStage() || resumeAfterSave != null || changingFiles(); }

    public String writeRefusal() {
        if (writeSave != null || changingFiles()) return "Branch switch is preparing or updating documents";
        if (stageSave != null || preparingStage()) return "Save and stage is still preparing; wait or press Esc to cancel";
        return "";
    }

    public Set<String> dirtyPaths(RepositorySnapshot.Location location) {
        var paths = new HashSet<String>();
        var root = Path.of(java.net.URI.create(location.workTree()));
        for (var view : host.presentations()) {
            var subject = host.subject(view);
            if (subject == null || host.logSubject(subject)) continue;
            Path path = JvmDocumentStorage.boundPhysicalPath(subject.binding());
            if (dirty(subject) && path != null && path.startsWith(root)) paths.add(path.toUri().toString());
        }
        return Set.copyOf(paths);
    }

    public Set<String> dirtyPaths(RepositoryWrite.Request request) {
        var impact = GitDocumentImpact.of(request);
        return dirtyPaths(request.location()).stream()
            .filter(path -> impact.affects(Path.of(java.net.URI.create(path))))
            .collect(java.util.stream.Collectors.toSet());
    }

    private boolean dirty(DocumentSaveSubject subject) { return host.dirty(subject); }

    public void saveBeforeWrite(RepositoryWrite.Request request, boolean copy) {
        if (!host.writeAvailable() || fileIo.busy()) return;
        var dirty = dirtyPaths(request);
        for (var view : host.presentations()) {
            var subject = host.subject(view);
            if (subject == null) continue;
            Path path = JvmDocumentStorage.boundPhysicalPath(subject.binding());
            if (path == null || !dirty.contains(path.toUri().toString()) || !dirty(subject)) continue;
            var source = host.source(subject.documentId());
            if (source != null && host.subject(source) == subject) view = source;
            host.select(view);
            writeSave = new WriteSave(request, subject.documentId(), host.projectGeneration());
            host.save(copy);
            host.invalidate();
            return;
        }
        host.resume(request);
    }

    public void saveAndStage(RepositoryStage.Request request) {
        if (!host.writeAvailable() || fileIo.busy()) { host.warning("Wait for the current file operation"); return; }
        Path path = GitDocumentImpact.stagePath(request);
        activateUnsaved(path);
        var subject = host.subject(host.activePresentation());
        if (subject == null || !path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()))) {
            host.warning("The selected document is no longer open"); return;
        }
        stageSave = new StageSave(request, subject.documentId(), host.projectGeneration());
        host.save(false);
        if (stageSave != null && !subject.io().busy() && !host.modalOpen()) stageSave = null;
    }

    public void activateUnsaved(Path path) {
        for (var view : host.presentations()) {
            var subject = host.subject(view);
            if (subject != null && path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding()))) {
                var source = host.source(subject.documentId());
                host.select(source == null ? view : source);
                return;
            }
        }
    }

    public void saved(DocumentIoCoordinator.Saved saved) {
        if (closed) return;
        prepareStage(saved);
        var pending = writeSave;
        if (pending != null && pending.document().equals(saved.documentId())) {
            writeSave = null;
            if (pending.project() == host.projectGeneration() && host.current(pending.request().location()))
                resumeAfterSave = pending.request();
            else pending.request().close();
        }
    }

    public void saveStopped(DocumentId document) {
        if (stageSave != null && stageSave.document().equals(document)) stageSave = null;
    }

    public void cancelSave(ViewId owner) {
        if (stageSave == null) return;
        var source = host.source(stageSave.document());
        if (owner == null || source == null || owner.equals(host.sourceView(stageSave.document()))) stageSave = null;
    }

    public void cancelStagePreparation() {
        stagePreparation.cancelRead();
        host.info("Save completed; Stage cancelled");
    }

    private boolean open(DocumentId document, Path path) {
        return host.presentations().stream().anyMatch(view -> {
            var subject = host.subject(view);
            return subject != null && subject.documentId().equals(document)
                && (path == null || path.equals(JvmDocumentStorage.boundPhysicalPath(subject.binding())));
        });
    }

    private void prepareStage(DocumentIoCoordinator.Saved saved) {
        var pending = stageSave;
        if (pending == null || !pending.document().equals(saved.documentId())) return;
        stageSave = null;
        if (!open(saved.documentId(), null) || pending.project() != host.projectGeneration()
            || !host.current(pending.request().location()) || !(saved.receipt().baseline() instanceof FileBaseline baseline)
            || !baseline.target().equals(GitDocumentImpact.stagePath(pending.request()))) {
            host.warning("Save completed; Git context changed, review before staging"); return;
        }
        stagePreparation.submit(() -> {
            try {
                var state = service.status(pending.request().location().workTree(), host::disposed);
                if (!(state instanceof RepositoryService.Ready ready) || !ready.snapshot().head().equals(pending.request().head())
                    || !ready.snapshot().location().equals(pending.request().location()))
                    return new RepositoryStage.Failure(RepositoryService.Problem.CONTEXT_CHANGED, "Repository changed after Save");
                var entry = ready.snapshot().entries().stream()
                    .filter(e -> e.path().equals(pending.request().comparison().entry().path())).findFirst().orElse(null);
                if (entry == null) return new RepositoryStage.Failure(RepositoryService.Problem.INVALID_RESPONSE, "Saved file has no changes to stage");
                return service.prepareStage(new RepositoryComparison.Request(ready.snapshot().location(), ready.snapshot().head(), entry,
                    RepositoryComparison.Kind.UNSTAGED), RepositoryStage.Action.STAGE, host::disposed);
            } finally { host.invalidate(); }
        }, result -> {
            if (closed || pending.project() != host.projectGeneration() || !host.current(pending.request().location())
                || !open(pending.document(), baseline.target())) return;
            if (result.succeeded() && result.value() instanceof RepositoryStage.Prepared prepared
                && prepared.request().version().diskDigest().equals(baseline.sha256())
                && prepared.request().version().diskSize() == baseline.byteSize()) host.write(prepared.request());
            else host.warning(result.succeeded() && result.value() instanceof RepositoryStage.Failure failure
                ? failure.message() : "Saved file changed after Save; review before staging");
        });
        host.invalidate();
    }

    /** Called after collecting document receipts, so a successful Save wins over cancellation detection. */
    public void settle() {
        settleStageSave();
        settleWriteSave();
        reconcile();
    }

    private void settleStageSave() {
        if (stageSave == null) return;
        for (var view : host.presentations()) {
            var subject = host.subject(view);
            if (subject == null || !subject.documentId().equals(stageSave.document())) continue;
            if (subject.io().busy() || host.savePending(view)) return;
        }
        stageSave = null;
    }

    private void settleWriteSave() {
        if (resumeAfterSave != null && !host.modalOpen() && !host.pickerOpen() && !fileIo.busy()) {
            var request = resumeAfterSave; resumeAfterSave = null;
            host.resume(request);
        }
        var pending = writeSave;
        if (pending == null || fileIo.busy()) return;
        for (var view : host.presentations()) {
            var subject = host.subject(view);
            if (subject != null && subject.documentId().equals(pending.document())
                && (subject.io().busy() || host.modalOpen())) return;
        }
        writeSave = null;
        pending.request().close();
        host.info("Git file operation cancelled; document text and Undo kept");
    }

    public boolean prepareWrite(RepositoryWrite.Request request) {
        if (closed || changingFiles()) return false;
        if (!GitDocumentImpact.changesFiles(request)) return true;
        if (fileIo.busy() || host.bindings().stream().anyMatch(binding -> binding.subject().io().busy()) || !dirtyPaths(request).isEmpty()) {
            host.warning("Documents changed; finish file operations and reopen the Git action"); return false;
        }
        externalChanges.close();
        host.beforeFileChanges();
        fileChange = new Writing(request);
        host.searchChanged();
        return true;
    }

    public void written(RepositoryWrite.Request request, Runnable refreshProject) {
        // Check result can report the same operation again, even during a reload.
        // Only the original write gets to reconcile its working files.
        if (!(fileChange instanceof Writing writing) || writing.request() != request) return;
        var impact = GitDocumentImpact.of(request);
        var reloads = new ArrayDeque<FileOperationWorkflow.Binding>();
        fileChange = new Reloading(reloads);
        host.suspendExternalFiles();
        for (var binding : host.bindings()) {
            Path path = JvmDocumentStorage.boundPhysicalPath(binding.expected());
            if (path != null && impact.affects(path)) reloads.add(binding);
        }
        refreshProject.run();
        host.searchChanged();
        reconcile();
    }

    private void reconcile() {
        if (!(fileChange instanceof Reloading reloading) || host.writesBusy() || externalChanges.busy() || fileIo.busy()) return;
        var reloads = reloading.remaining();
        while (!reloads.isEmpty()) {
            var binding = reloads.removeFirst(); var subject = binding.subject();
            if (!host.liveSubject(subject) || !subject.binding().equals(binding.expected())) continue;
            boolean dirty = dirty(subject);
            if (dirty) { host.reloadNotice(subject, "Working file changed; unsaved text kept. Use Update from disk explicitly."); continue; }
            if (externalChanges.start(subject, null, false)) return;
            host.reloadNotice(subject, "Working file changed; document kept. Update from disk when file operations finish.");
        }
        fileChange = null;
        host.searchChanged();
        host.invalidate();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        stagePreparation.close(0); stageSave = null;
        Set<RepositoryWrite.Request> abandoned = Collections.newSetFromMap(new IdentityHashMap<>());
        if (writeSave != null) abandoned.add(writeSave.request());
        if (resumeAfterSave != null) abandoned.add(resumeAfterSave);
        writeSave = null; resumeAfterSave = null;
        for (var request : abandoned) request.close();
        fileChange = null;
    }
}
