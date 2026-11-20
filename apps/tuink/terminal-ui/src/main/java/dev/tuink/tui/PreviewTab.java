package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.FrozenDocumentSession;
import java.util.Objects;

/** Immutable membership attachment. Only the tab's UI state is retained across binding changes. */
final class PreviewTab implements DocumentPresentation {
    sealed interface Source permits LiveSource, ClosedSnapshot {}
    record LiveSource(DocumentId documentId, ViewId viewId) implements Source {
        LiveSource { Objects.requireNonNull(documentId); Objects.requireNonNull(viewId); }
    }
    record ClosedSnapshot(FrozenDocumentSession subject) implements Source {
        ClosedSnapshot { Objects.requireNonNull(subject); }
        FrozenDocumentSource source() { return subject.source(); }
    }

    private final PresentationId presentationId;
    private final PresentationGroupId groupId;
    private final Source source;
    private final long generation;
    private final TabUiState uiState;
    private final boolean replacesSource;
    private final java.lang.ref.WeakReference<FrozenDocumentSource> admittedRead;

    PreviewTab(TerminalEditorApp.EditorTab editor) {
        this(PresentationId.create(), editor.groupId(),
            new LiveSource(editor.documentSession().document().documentId(), editor.documentSession().viewId()),
            0, new TabUiState(), false);
        var options = editor.uiState().searchUi;
        uiState.searchUi = new SearchController.SearchUiOptions(options.caseSensitive(), options.matchMode(), false, options.wholeWord());
    }

    static PreviewTab replacing(TerminalEditorApp.EditorTab editor, long generation) {
        return new PreviewTab(editor.presentationId(), editor.groupId(),
            new LiveSource(editor.documentSession().document().documentId(), editor.documentSession().viewId()),
            generation, editor.uiState(), true);
    }

    /** A clean, already validated read can enter Preview without allocating an editing engine. */
    static PreviewTab standalone(FrozenDocumentSource source) {
        return new PreviewTab(PresentationId.create(), PresentationGroupId.create(),
            new ClosedSnapshot(FrozenDocumentSession.create(source, false)), 0, new TabUiState(), false,
            new java.lang.ref.WeakReference<>(source));
    }

    private PreviewTab(PresentationId presentationId, PresentationGroupId groupId, Source source,
        long generation, TabUiState uiState, boolean replacesSource) {
        this(presentationId, groupId, source, generation, uiState, replacesSource, null);
    }

    private PreviewTab(PresentationId presentationId, PresentationGroupId groupId, Source source,
        long generation, TabUiState uiState, boolean replacesSource, java.lang.ref.WeakReference<FrozenDocumentSource> admittedRead) {
        this.presentationId = Objects.requireNonNull(presentationId);
        this.groupId = Objects.requireNonNull(groupId);
        this.source = Objects.requireNonNull(source);
        this.generation = generation;
        this.uiState = Objects.requireNonNull(uiState);
        this.replacesSource = replacesSource;
        this.admittedRead = admittedRead;
    }

    @Override public PresentationId presentationId() { return presentationId; }
    @Override public PresentationGroupId groupId() { return groupId; }
    @Override public TabUiState uiState() { return uiState; }
    Source source() { return source; }
    @Override public long generation() { return generation; }
    @Override public ViewId editingViewId() { return source instanceof LiveSource live ? live.viewId() : null; }
    @Override public ActiveSurface.Kind kind() {
        return source instanceof ClosedSnapshot ? ActiveSurface.Kind.FROZEN_PREVIEW : ActiveSurface.Kind.LIVE_PREVIEW;
    }
    @Override public DocumentId documentId() {
        return source instanceof LiveSource live ? live.documentId() : ((ClosedSnapshot) source).subject().documentId();
    }
    @Override public dev.tuink.editor.session.document.DocumentSaveSubject documentSubject(TerminalEditorApp.SessionContext workspace) {
        if (source instanceof ClosedSnapshot frozen) return frozen.subject();
        var owner = workspace.source(editingViewId());
        return owner == null ? null : owner.documentSession().document();
    }
    boolean replacesSource() { return replacesSource; }
    /** Proof is invalidated by any replacement envelope; it never retains an old snapshot's memory. */
    boolean provesRead(FrozenDocumentSource captured) { return admittedRead != null && admittedRead.get() == captured; }

    PreviewTab freeze(FrozenDocumentSource captured) { return freeze(captured, false); }

    PreviewTab freeze(FrozenDocumentSource captured, boolean retainedLocalEdits) {
        if (replacesSource) throw new IllegalStateException("A replacement Preview retires with its editing owner");
        return new PreviewTab(presentationId, groupId, new ClosedSnapshot(FrozenDocumentSession.create(captured, retainedLocalEdits)),
            Math.incrementExact(generation), uiState, false);
    }

    PreviewTab saved() {
        return new PreviewTab(presentationId, groupId, source, Math.incrementExact(generation), uiState, replacesSource, admittedRead);
    }

    void close() {
        if (source instanceof ClosedSnapshot frozen) frozen.subject().close();
        uiState.close();
    }

    PreviewTab relink(TerminalEditorApp.EditorTab editor) {
        return new PreviewTab(presentationId, groupId,
            new LiveSource(editor.documentSession().document().documentId(), editor.documentSession().viewId()),
            Math.incrementExact(generation), uiState, replacesSource);
    }
}
