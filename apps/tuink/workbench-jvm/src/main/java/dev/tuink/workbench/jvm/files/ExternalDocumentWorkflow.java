package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.ResourceBinding;
import java.nio.file.Path;
import java.util.Objects;

/** Admission and application of exact external versions; frontend effects follow a committed document update. */
public final class ExternalDocumentWorkflow {
    public interface Host {
        boolean disposed();
        boolean live(DocumentSaveSubject subject);
        boolean autoReload();
        DocumentId competingEditor(DocumentSaveSubject subject, FileBaseline target);
        void missing(DocumentSaveSubject subject, ResourceBinding expected, Path path);
        void updated(DocumentSaveSubject subject, boolean automatic);
        void status(DocumentSaveSubject subject, String message, boolean error);
        void invalidate();
    }
    private final ExternalDocumentNotices notices;
    private final Host host;
    public ExternalDocumentWorkflow(ExternalDocumentNotices notices, Host host) {
        this.notices = Objects.requireNonNull(notices); this.host = Objects.requireNonNull(host);
    }
    public static boolean autoReloadAllowed(DocumentSaveSubject subject, boolean enabled) {
        return enabled && !subject.unsavedExternalChanges()
            && (!(subject instanceof FrozenDocumentSession frozen) || !frozen.hasLocalEdits());
    }
    public void accept(ExternalChangeController.Outcome outcome) {
        var attempt = outcome.attempt();
        var subject = attempt.subject();
        if (host.disposed() || !host.live(subject) || !subject.binding().equals(attempt.expected())) return;
        if (attempt.automatic() && !autoReloadAllowed(subject, host.autoReload())) return;
        if (ExternalChangeController.generation(subject) != attempt.generation()) {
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
            host.missing(subject, attempt.expected(), attempt.path());
            return;
        }
        if (result.loaded() == null) {
            host.status(subject, "Cannot read the external version; current text and history were kept"
                + (result.failure() == null ? "" : ": " + result.failure()), true);
            return;
        }
        if(result.kind()==ExternalFileObserver.Kind.UNCHANGED&&!subject.unsavedExternalChanges()
                &&(!(subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen)||!frozen.hasLocalEdits())) {
            notices.clear(subject.documentId());return;
        }
        if (!attempt.automatic() && shown != null && !Objects.equals(shown.observation().version(), result.version())) {
            notices.show(new ExternalFileObserver.Observation(subject, subject.binding(),
                ExternalChangeController.generation(subject), attempt.path(), subject.reopenMode(),
                ExternalFileObserver.Kind.CHANGED, result.loaded(), result.version(), result.failure()));
            host.status(subject, "The file changed again; choose Update from disk for the new version", false);
            return;
        }
        // Existing bindings can legitimately be shared by restored drafts. Only
        // a new target needs a fresh ownership check, after all asynchronous work.
        if (subject instanceof EditorDocumentSession && result.loaded().baseline() instanceof FileBaseline target
                && (!(attempt.expected().version() instanceof FileBaseline prior) || !prior.target().equals(target.target()))) {
            var other = host.competingEditor(subject, target);
            if (other != null) {
                notices.conflict(new ExternalFileObserver.Observation(subject, attempt.expected(), attempt.generation(),
                    attempt.path(), attempt.mode(), ExternalFileObserver.Kind.CHANGED, result.loaded(), result.version(), null), other);
                host.invalidate();
                return;
            }
        }
        try {
            boolean accepted = subject instanceof dev.tuink.editor.session.document.FrozenDocumentSession frozen
                ? outcome.frozenComparison() != null && frozen.acceptExternal(attempt.frozen(), outcome.frozenComparison(), true)
                : subject instanceof dev.tuink.editor.session.document.EditorDocumentSession live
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
