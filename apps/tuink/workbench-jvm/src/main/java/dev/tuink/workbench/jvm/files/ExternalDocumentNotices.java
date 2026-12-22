package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.ResourceBinding;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One unresolved external byte version per document; independent of transient and resource-loss notices. */
public final class ExternalDocumentNotices {
    public record Notice(ExternalFileObserver.Observation observation, Object scopeId, boolean busy,
                         DocumentId competingEditor) {
        public Notice { Objects.requireNonNull(observation); Objects.requireNonNull(scopeId); }
        public DocumentSaveSubject subject() { return observation.file().subject(); }
        public ResourceBinding expected() { return observation.file().expected(); }
        public long generation() { return observation.file().generation(); }
        public Path path() { return observation.file().path(); }
        public DocumentLoad loaded() { return observation.loaded(); }
        public Object version() { return observation.version(); }
        public String failure() { return observation.failure(); }
    }

    private final Map<DocumentId, Notice> entries = new HashMap<>();

    public Notice notice(DocumentId id) { return id == null ? null : entries.get(id); }
    public boolean visible(DocumentId id) { return notice(id) != null; }
    public boolean busy(DocumentId id) { Notice notice = notice(id); return notice != null && notice.busy(); }
    public Object scopeId(DocumentId id) { Notice notice = notice(id); return notice == null ? null : notice.scopeId(); }

    /** A retained Preview can take over the same document from the source editor. */
    public void synchronize(DocumentSaveSubject subject) {
        if (subject == null) return;
        var previous = notice(subject.documentId());
        if (previous == null || previous.subject() == subject) return;
        var file = ObservedFile.capture(subject);
        if (file != null && previous.path().equals(file.path()))
            show(new ExternalFileObserver.Observation(file, subject.reopenMode(), ExternalFileObserver.Kind.CHANGED,
                previous.loaded(), previous.version(), previous.failure()));
    }

    /** Repeated observations of one byte version retain its painted identity and any pending decision. */
    public boolean show(ExternalFileObserver.Observation observation) {
        Objects.requireNonNull(observation);
        if (observation.kind() != ExternalFileObserver.Kind.CHANGED || observation.version() == null)
            throw new IllegalArgumentException("Only a changed external version can own this notice");
        DocumentId id = observation.file().subject().documentId();
        Notice previous = entries.get(id);
        boolean same = previous != null && previous.subject() == observation.file().subject()
            && previous.expected().equals(observation.file().expected())
            && ExternalFileObserver.sameVersion(previous.observation(), observation);
        if (same && previous.busy()) return false;
        entries.put(id, new Notice(observation, same ? previous.scopeId() : new Object(), false,
            same ? previous.competingEditor() : null));
        return !same;
    }

    public void conflict(ExternalFileObserver.Observation observation, DocumentId owner) {
        entries.put(observation.file().subject().documentId(), new Notice(observation, new Object(), false, Objects.requireNonNull(owner)));
    }

    /** Dismissing a navigation offer never acknowledges or authorizes the external version. */
    public void dismissConflict(Notice expected) {
        var id = expected.subject().documentId();
        if (entries.get(id) == expected)
            entries.put(id, new Notice(expected.observation(), expected.scopeId(), expected.busy(), null));
    }

    public boolean setBusy(Notice expected, boolean busy) {
        Objects.requireNonNull(expected);
        DocumentId id = expected.subject().documentId();
        Notice current = entries.get(id);
        if (current == null || current.scopeId() != expected.scopeId() || current.subject() != expected.subject()) return false;
        entries.put(id, new Notice(current.observation(), current.scopeId(), busy, current.competingEditor()));
        return true;
    }

    public boolean clearIfCurrent(Notice expected) {
        Objects.requireNonNull(expected);
        DocumentId id = expected.subject().documentId();
        Notice current = entries.get(id);
        if (current == null || current.scopeId() != expected.scopeId() || current.subject() != expected.subject()) return false;
        entries.remove(id);
        return true;
    }

    public void clear(DocumentId id) { entries.remove(id); }
    public void saved(DocumentId id) { clear(id); }
    public void retain(Set<DocumentId> documents) {
        entries.keySet().retainAll(documents);
        for (var notice : entries.values())
            if (notice.competingEditor() != null && !documents.contains(notice.competingEditor())) dismissConflict(notice);
    }
}
