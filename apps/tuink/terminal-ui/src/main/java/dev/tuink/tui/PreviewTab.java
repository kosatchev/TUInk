package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.workbench.presentation.DocumentPreview;

/** Terminal view state attached to the shared document projection membership. */
final class PreviewTab implements DocumentPresentation {
    private final DocumentPreview model;
    private final TabUiState uiState;
    PreviewTab(TerminalEditorApp.EditorTab editor) {
        this(DocumentPreview.linked(editor.documentSession().document().documentId(), editor.documentSession().viewId(), editor.groupId()), new TabUiState());
        var options = editor.uiState().searchUi;
        uiState.searchUi = new SearchController.SearchUiOptions(options.caseSensitive(), options.matchMode(), false, options.wholeWord());
    }
    private PreviewTab(DocumentPreview model, TabUiState uiState) { this.model = model; this.uiState = uiState; }
    static PreviewTab replacing(TerminalEditorApp.EditorTab editor, long generation) {
        return new PreviewTab(DocumentPreview.replacing(editor.presentationId(), editor.groupId(),
            editor.documentSession().document().documentId(), editor.documentSession().viewId(), generation), editor.uiState());
    }
    static PreviewTab standalone(FrozenDocumentSource source) { return new PreviewTab(DocumentPreview.standalone(source), new TabUiState()); }
    static PreviewTab attach(DocumentPreview model, TabUiState state) { return new PreviewTab(model, state); }
    DocumentPreview model() { return model; }
    PreviewTab withModel(DocumentPreview next) { return new PreviewTab(next, uiState); }
    @Override public PresentationId presentationId() { return model.id(); }
    @Override public PresentationGroupId groupId() { return model.group(); }
    @Override public TabUiState uiState() { return uiState; }
    DocumentPreview.Source source() { return model.source(); }
    @Override public long generation() { return model.generation(); }
    @Override public ViewId editingViewId() { return model.editingViewId(); }
    @Override public ActiveSurface.Kind kind() {
        return model.source() instanceof DocumentPreview.ClosedSnapshot ? ActiveSurface.Kind.FROZEN_PREVIEW : ActiveSurface.Kind.LIVE_PREVIEW;
    }
    @Override public DocumentId documentId() { return model.documentId(); }
    @Override public DocumentSaveSubject documentSubject(TerminalEditorApp.SessionContext workspace) {
        if (model.source() instanceof DocumentPreview.ClosedSnapshot frozen) return frozen.subject();
        var owner = workspace.source(editingViewId()); return owner == null ? null : owner.documentSession().document();
    }
    boolean replacesSource() { return model.replacesSource(); }
    boolean provesRead(FrozenDocumentSource source) { return model.provesRead(source); }
    PreviewTab freeze(FrozenDocumentSource source) { return freeze(source, false); }
    PreviewTab freeze(FrozenDocumentSource source, boolean retainedLocalEdits) { return withModel(model.freeze(source, retainedLocalEdits)); }
    PreviewTab saved() { return withModel(model.saved()); }
    void close() { model.close(); uiState.close(); }
    PreviewTab relink(TerminalEditorApp.EditorTab editor) {
        return withModel(model.relink(editor.documentSession().document().documentId(), editor.documentSession().viewId(), editor.groupId()));
    }
}
