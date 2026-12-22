package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.FileBaseline;
import java.nio.file.Path;
import java.util.Objects;

/** Admission and application of exact external versions; frontend effects follow a committed document update. */
public final class ExternalDocumentWorkflow {
    public interface Host {
        boolean disposed();
        boolean live(DocumentSaveSubject subject);
        boolean autoReload();
        DocumentId competingEditor(DocumentSaveSubject subject, FileBaseline target);
        boolean followingLog(DocumentSaveSubject subject);
        void detached(FileOperationWorkflow.Binding binding, Path path);
        void updated(DocumentSaveSubject subject, boolean automatic);
        void status(DocumentSaveSubject subject, String message, boolean error);
        void invalidate();
    }
    private final ExternalDocumentNotices notices;
    private final Host host;
    public ExternalDocumentWorkflow(ExternalDocumentNotices notices, Host host) {
        this.notices = Objects.requireNonNull(notices); this.host = Objects.requireNonNull(host);
    }

    private static boolean unmodified(DocumentSaveSubject subject) {
        return !subject.unsavedExternalChanges()
            && (!(subject instanceof FrozenDocumentSession frozen) || !frozen.hasLocalEdits());
    }

    /** Passive results may wait behind file operations. A content miss requires a fresh attribute check. */
    public void collect(ResourcePresenceObserver presence, ExternalFileObserver files, ExternalChangeController changes) {
        for (var observation : presence.poll()) {
            if (observation.presence() == ResourcePresenceObserver.Presence.MISSING)
                detach(observation.file());
        }
        for (var observation : files.poll()) {
            var subject = observation.file().subject();
            if (observation.kind() == ExternalFileObserver.Kind.MISSING) {
                if (observing(subject)) presence.confirmMissing(observation.file());
            } else if (observation.kind() == ExternalFileObserver.Kind.CHANGED && observing(subject)) {
                if (notices.show(observation)) host.invalidate();
                if (observation.loaded() != null && host.autoReload() && unmodified(subject))
                    changes.start(subject, notices.notice(subject.documentId()), true);
            }
        }
    }

    private boolean observing(DocumentSaveSubject subject) {
        return !host.disposed() && !host.followingLog(subject) && host.live(subject);
    }

    /** The last complete snapshot has just left its log reader and must be detached before Save is possible. */
    public void retainMissingLog(DocumentSaveSubject subject, Path path) {
        var file = ObservedFile.existing(subject);
        if (file != null && file.path().equals(path)) detach(file);
    }

    private void detach(ObservedFile file) {
        var subject = file.subject();
        if (file.expected().disposition() != SaveDisposition.REPLACE_EXISTING || !file.current() || !observing(subject)) return;
        if (!subject.relocateResource(file.expected(), ResourceBinding.unbound())) return;
        notices.clear(subject.documentId());
        host.detached(new FileOperationWorkflow.Binding(subject, file.expected()), file.path());
        host.invalidate();
    }

    public void accept(ExternalChangeController.Outcome outcome) {
        var attempt = outcome.attempt();
        var file = attempt.file();
        var subject = file.subject();
        if (!file.currentBinding() || !observing(subject)) return;
        if (attempt.automatic() && (!host.autoReload() || !unmodified(subject))) return;
        if (ObservedFile.generation(subject) != file.generation()) {
            if (!attempt.automatic()) host.status(subject, "The document changed while checking the file; choose Update from disk again", false);
            return;
        }
        var shown = attempt.notice();
        if (shown != null && notices.scopeId(subject.documentId()) != shown.scopeId()) return;
        var result = outcome.result();
        if (outcome.failure() != null || result == null) {
            host.status(subject, "Cannot read the external file; current text was kept", true);
            return;
        }
        if (result.kind() == ExternalFileObserver.Kind.MISSING) {
            // This is the requested re-read, including Git reconciliation while passive checks are suspended.
            detach(file);
            return;
        }
        if (result.loaded() == null) {
            host.status(subject, "Cannot read the external version; current text and history were kept"
                + (result.failure() == null ? "" : ": " + result.failure()), true);
            return;
        }
        if (result.kind() == ExternalFileObserver.Kind.UNCHANGED && unmodified(subject)) {
            notices.clear(subject.documentId());
            return;
        }
        if (!attempt.automatic() && shown != null && !Objects.equals(shown.observation().version(), result.version())) {
            notices.show(new ExternalFileObserver.Observation(file, subject.reopenMode(),
                ExternalFileObserver.Kind.CHANGED, result.loaded(), result.version(), result.failure()));
            host.status(subject, "The file changed again; choose Update from disk for the new version", false);
            return;
        }
        // Existing bindings can legitimately be shared by restored drafts. Only
        // a new target needs a fresh ownership check, after all asynchronous work.
        if (subject instanceof EditorDocumentSession && result.loaded().baseline() instanceof FileBaseline target
                && (!(file.expected().version() instanceof FileBaseline prior) || !prior.target().equals(target.target()))) {
            var other = host.competingEditor(subject, target);
            if (other != null) {
                notices.conflict(new ExternalFileObserver.Observation(file, attempt.mode(), ExternalFileObserver.Kind.CHANGED, result.loaded(), result.version(), null), other);
                host.invalidate();
                return;
            }
        }
        try {
            boolean accepted = subject instanceof FrozenDocumentSession frozen
                ? outcome.frozenComparison() != null && frozen.acceptExternal(attempt.frozen(), outcome.frozenComparison(), true)
                : subject instanceof EditorDocumentSession live
                    && outcome.liveComparison() != null && live.acceptExternal(attempt.live(), outcome.liveComparison(), true);
            if (!accepted) {
                host.status(subject, "The document is no longer available for this external update", false);
                return;
            }
        } catch (dev.tuink.core.DocumentEditLimitException exhausted) {
            host.status(subject, "Not enough memory to accept the external version; current text and history were kept", true);
            return;
        }
        notices.clear(subject.documentId());
        host.updated(subject, attempt.automatic());
        host.status(subject, attempt.automatic() ? "Automatically updated from disk"
            : "Updated from disk; Undo restores the previous text", false);
        host.invalidate();
    }

}
