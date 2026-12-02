package dev.tuink.workbench.presentation;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import dev.tuink.editor.storage.FrozenDocumentSource;
import java.lang.ref.WeakReference;
import java.util.Objects;

/** Immutable document projection membership; frontend view state is kept by its attachment. */
public final class DocumentPreview implements AutoCloseable {
    public sealed interface Source permits LiveSource, ClosedSnapshot {}
    public record LiveSource(DocumentId documentId, ViewId viewId) implements Source {
        public LiveSource { Objects.requireNonNull(documentId); Objects.requireNonNull(viewId); }
    }
    public record ClosedSnapshot(FrozenDocumentSession subject) implements Source {
        public ClosedSnapshot { Objects.requireNonNull(subject); }
        public FrozenDocumentSource source() { return subject.source(); }
    }
    private final PresentationId id;
    private final PresentationGroupId group;
    private final Source source;
    private final long generation;
    private final boolean replacesSource;
    private final WeakReference<FrozenDocumentSource> admittedRead;

    private DocumentPreview(PresentationId id, PresentationGroupId group, Source source, long generation,
        boolean replacesSource, WeakReference<FrozenDocumentSource> admittedRead) {
        this.id = Objects.requireNonNull(id); this.group = Objects.requireNonNull(group);
        this.source = Objects.requireNonNull(source); this.generation = generation;
        this.replacesSource = replacesSource; this.admittedRead = admittedRead;
    }
    public static DocumentPreview linked(DocumentId document, ViewId view, PresentationGroupId group) {
        return new DocumentPreview(PresentationId.create(), group, new LiveSource(document, view), 0, false, null);
    }
    public static DocumentPreview replacing(PresentationId id, PresentationGroupId group, DocumentId document, ViewId view, long generation) {
        return new DocumentPreview(id, group, new LiveSource(document, view), generation, true, null);
    }
    public static DocumentPreview standalone(FrozenDocumentSource source) {
        return new DocumentPreview(PresentationId.create(), PresentationGroupId.create(),
            new ClosedSnapshot(FrozenDocumentSession.create(source, false)), 0, false, new WeakReference<>(source));
    }
    public PresentationId id() { return id; }
    public PresentationGroupId group() { return group; }
    public Source source() { return source; }
    public long generation() { return generation; }
    public boolean replacesSource() { return replacesSource; }
    public ViewId editingViewId() { return source instanceof LiveSource live ? live.viewId() : null; }
    public DocumentId documentId() {
        return source instanceof LiveSource live ? live.documentId() : ((ClosedSnapshot) source).subject().documentId();
    }
    /** Replacement envelopes revoke this proof without retaining an obsolete source root. */
    public boolean provesRead(FrozenDocumentSource captured) { return admittedRead != null && admittedRead.get() == captured; }
    public DocumentPreview freeze(FrozenDocumentSource captured, boolean retainedLocalEdits) {
        if (replacesSource) throw new IllegalStateException("A replacement Preview retires with its editing owner");
        return new DocumentPreview(id, group, new ClosedSnapshot(FrozenDocumentSession.create(captured, retainedLocalEdits)),
            Math.incrementExact(generation), false, null);
    }
    public DocumentPreview saved() {
        return new DocumentPreview(id, group, source, Math.incrementExact(generation), replacesSource, admittedRead);
    }
    public DocumentPreview relink(DocumentId document, ViewId view, PresentationGroupId group) {
        return new DocumentPreview(id, group, new LiveSource(document, view), Math.incrementExact(generation), replacesSource, null);
    }
    @Override public void close() { if (source instanceof ClosedSnapshot frozen) frozen.subject().close(); }
}
