package dev.tuink.workbench.jvm.files;

import dev.tuink.workbench.jvm.files.ExternalDocumentNotices;
import dev.tuink.workbench.jvm.files.ExternalFileObserver;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/** Revalidates an explicit owner decision without reading files on the window thread. */
public final class ExternalChangeController implements AutoCloseable {
    public record Attempt(DocumentSaveSubject subject, ResourceBinding expected, long generation, Path path,
        DocumentOpenMode mode, ExternalDocumentNotices.Notice notice, boolean automatic,
        FrozenDocumentSession.PreparedExternal frozen, PreparedExternalDocument live, StorageOperation preparation) {}
    public record Outcome(Attempt attempt, ExternalFileObserver.ReadResult result, IOException failure,
        FrozenDocumentSession.ExternalComparison frozenComparison, PreparedExternalDocument.Comparison liveComparison) {}
    private record PreparedRead(ExternalFileObserver.ReadResult result,
        FrozenDocumentSession.ExternalComparison frozenComparison, PreparedExternalDocument.Comparison liveComparison) {}

    private final DocumentIoController io;
    private final ExternalDocumentNotices notices;
    private final Consumer<Outcome> accepted;
    private final Runnable invalidate;
    private Attempt pending;
    private DocumentIoController.Operation operation;

    public ExternalChangeController(DocumentIoController io, ExternalDocumentNotices notices,
        Consumer<Outcome> accepted, Runnable invalidate) {
        this.io = Objects.requireNonNull(io);
        this.notices = Objects.requireNonNull(notices);
        this.accepted = Objects.requireNonNull(accepted);
        this.invalidate = Objects.requireNonNull(invalidate);
    }

    public boolean busy() { return pending != null; }

    public boolean start(DocumentSaveSubject subject, ExternalDocumentNotices.Notice notice, boolean automatic) {
        if (subject == null || pending != null || io.busy() || subject.io().busy()
            || subject.io().state() == DocumentIoCoordinator.State.STOPPED) return false;
        ResourceBinding binding = subject.binding();
        Path path = JvmDocumentStorage.pathOf(binding.resource());
        if (path == null || notice != null && (notice.subject() != subject || !notice.expected().equals(binding))) return false;
        if (notice != null && !notices.setBusy(notice, true)) return false;
        Attempt attempt = new Attempt(subject, binding, generation(subject), path, subject.reopenMode(), notice, automatic,
            subject instanceof FrozenDocumentSession frozen ? frozen.prepareExternal() : null,
            subject instanceof EditorDocumentSession live ? live.prepareExternal(binding) : null,
            new StorageOperation(StorageOperation.Phase.STAGING));
        pending = attempt;
        DocumentOpenMode mode = attempt.mode();
        StorageOperation preparation = attempt.preparation();
        FrozenDocumentSession.PreparedExternal frozen = attempt.frozen();
        PreparedExternalDocument live = attempt.live();
        io.submit(() -> {
            var read = ExternalFileObserver.read(binding, path, mode);
            preparation.checkCancelled();
            var compared = frozen == null || read.loaded() == null ? null : frozen.compare(read.loaded(), preparation);
            var liveCompared = live == null || read.loaded() == null ? null : live.compare(read.loaded(), preparation);
            return new PreparedRead(read, compared, liveCompared);
        }, completion -> {
            if (pending != attempt) return;
            pending = null;
            operation = null;
            if (notice != null) notices.setBusy(notice, false);
            PreparedRead read = completion.value();
            accepted.accept(new Outcome(attempt, read == null ? null : read.result(), completion.failure(),
                read == null ? null : read.frozenComparison(), read == null ? null : read.liveComparison()));
            invalidate.run();
        });
        if (pending == attempt) operation = io.pendingOperation();
        invalidate.run();
        return true;
    }

    public static long generation(DocumentSaveSubject subject) {
        if (subject instanceof EditorDocumentSession live) return live.status().recoveryRevision();
        if (subject instanceof FrozenDocumentSession frozen) return frozen.generation();
        throw new IllegalArgumentException("Unsupported document subject");
    }

    @Override public void close() {
        var attempt = pending;
        pending = null;
        if (attempt != null) attempt.preparation().requestCancellation();
        if (operation != null && io.pendingOperation() == operation) io.cancelRead();
        operation = null;
        if (attempt != null && attempt.notice() != null) notices.setBusy(attempt.notice(), false);
        invalidate.run();
    }
}
