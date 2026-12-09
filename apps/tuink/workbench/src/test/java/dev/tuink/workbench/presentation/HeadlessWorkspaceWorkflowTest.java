package dev.tuink.workbench.presentation;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.*;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.EditorWorkspace;
import dev.tuink.editor.storage.FrozenDocumentSource;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A second, headless attachment implementation executes the same application transitions as TUI. */
class HeadlessWorkspaceWorkflowTest {
    private static final class ViewState {
        Attachment replacement;
        FrozenDocumentSource rendered;
        long generation;
        boolean suspended, closed;
    }
    private record Attachment(PresentationId id, PresentationGroupId group, EditorWorkspace.Editing editing,
        DocumentPreview preview, ViewState state) {}
    private static final class Views implements WorkspaceWorkflow.Views<Attachment> {
        public PresentationId id(Attachment view) { return view.id(); }
        public PresentationGroupId group(Attachment view) { return view.group(); }
        public EditorWorkspace.Editing editing(Attachment view) { return view.editing(); }
        public ViewId editingViewId(Attachment view) { return view.editing() == null ? view.preview().editingViewId() : view.editing().viewId(); }
        public DocumentPreview preview(Attachment view) { return view == null ? null : view.preview(); }
        public Attachment replacement(Attachment view) { return view.state().replacement; }
        public void replacement(Attachment view, Attachment replacement) { view.state().replacement = replacement; }
        public long generation(Attachment view) { return view.preview() == null ? view.state().generation : view.preview().generation(); }
        public void generation(Attachment view, long generation) { view.state().generation = generation; }
        public boolean sameViewState(Attachment left, Attachment right) { return left.state() == right.state(); }
        public void suspendPreview(Attachment view) { view.state().suspended = true; }
        public void closeState(Attachment view) { view.state().closed = true; }
        public void closePreview(Attachment view) { view.preview().close(); closeState(view); }
        public FrozenDocumentSource renderedSource(Attachment view) { return view.state().rendered; }
        public boolean dirty(Attachment view) { return view.editing().document().status().dirty(); }
        public Attachment rehome(Attachment view, PresentationId id, PresentationGroupId group, Attachment stateOwner) {
            return new Attachment(id, group, view.editing(), null, stateOwner.state());
        }
        public Attachment grouped(Attachment view, PresentationGroupId group) { return rehome(view, view.id(), group, view); }
        public Attachment attachPreview(DocumentPreview model, Attachment stateOwner) {
            return new Attachment(model.id(), model.group(), null, model, stateOwner.state());
        }
    }
    private static Attachment source(String id) {
        var document = EditorDocumentSession.create(new DocumentId(id), List.of("base"));
        return new Attachment(PresentationId.create(), PresentationGroupId.create(),
            new EditorWorkspace.Editing(document, document.defaultViewId()), null, new ViewState());
    }
    private static Attachment preview(Attachment source) {
        var model = DocumentPreview.linked(source.editing().document().documentId(), source.editing().viewId(), source.group());
        return new Attachment(model.id(), model.group(), null, model, new ViewState());
    }
    @Test void closingTheLastSourceRetainsTheRenderedDirtySnapshotAndRetiresTheEditingOwner() {
        var workspace = new WorkspaceWorkflow<>(new Views()); var source = source("frozen");
        workspace.addAll(List.of(source)); var preview = preview(source); workspace.addPreview(preview, source.editing().viewId());
        var document = source.editing().document();
        document.execute(source.editing().viewId(), new DocumentCommand.Input("draft "));
        preview.state().rendered = document.freezeSource();
        workspace.remove(source.editing().viewId());
        assertTrue(workspace.sources().isEmpty()); assertFalse(document.ownsView(source.editing().viewId()));
        var retained = workspace.activePresentation();
        assertEquals(preview.id(), retained.id()); assertEquals(preview.group(), retained.group());
        var frozen = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, retained.preview().source()).subject();
        assertTrue(frozen.hasLocalEdits()); assertEquals("draft base", frozen.source().text().line(0));
        retained.preview().close();
    }
    @Test void sourceToPreviewHandoffPreservesTheLiveOwnerAndCanShowSourceAgain() {
        var workspace = new WorkspaceWorkflow<>(new Views()); var source = source("live");
        workspace.addAll(List.of(source)); var preview = preview(source); workspace.addPreview(preview, source.editing().viewId());
        assertTrue(workspace.retainSourceInPreview(source.editing().viewId()));
        assertEquals(1, workspace.presentations().size()); assertTrue(source.state().closed);
        var visible = workspace.activePresentation();
        assertTrue(visible.preview().replacesSource()); assertEquals(preview.id(), visible.id());
        assertTrue(source.editing().document().ownsView(source.editing().viewId()));
        assertTrue(workspace.showSource(source.editing().viewId()));
        assertNull(workspace.activePresentation().preview()); assertTrue(preview.state().suspended);
        workspace.remove(source.editing().viewId());
    }
    @Test void aDocumentPreviewBelongsToOneOfItsEditingViews() {
        var workspace = new WorkspaceWorkflow<>(new Views());
        var first = source("shared");
        var document = first.editing().document();
        var second = new Attachment(PresentationId.create(), PresentationGroupId.create(),
            new EditorWorkspace.Editing(document, document.attachView()), null, new ViewState());
        workspace.addAll(List.of(first, second));
        var preview = preview(first);
        workspace.addPreview(preview, first.editing().viewId());
        assertSame(preview, workspace.linkedPreview(first.editing().viewId()));
        assertSame(preview, workspace.previewFor(second.editing().viewId()));
        assertNull(workspace.linkedPreview(second.editing().viewId()));
        workspace.removePresentation(preview.id());
        workspace.remove(second.editing().viewId());
        workspace.remove(first.editing().viewId());
    }

    @Test void reorderingKeepsSelectionAndDocumentMembershipInTheSingleRegistry() {
        var workspace = new WorkspaceWorkflow<>(new Views()); var first = source("first"); var second = source("second");
        workspace.addAll(List.of(first, second)); workspace.activatePresentation(second.id());
        assertTrue(workspace.movePresentation(first.id(), 2));
        assertEquals(List.of(second, first), workspace.presentations()); assertSame(second, workspace.activePresentation());
        assertSame(first, workspace.source(first.editing().viewId()));
        workspace.remove(first.editing().viewId()); workspace.remove(second.editing().viewId());
    }
}
