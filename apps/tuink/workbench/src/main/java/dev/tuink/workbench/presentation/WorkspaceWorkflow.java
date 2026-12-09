package dev.tuink.workbench.presentation;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.EditorWorkspace;
import dev.tuink.editor.storage.FrozenDocumentSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Application-level presentation transitions over the single editor workspace registry. */
public class WorkspaceWorkflow<P> {
    private final EditorWorkspace<P> workspace = new EditorWorkspace<>();

    /**
     * Owner-thread attachment operations. Closing view state must not detach editing membership;
     * the single EditorWorkspace owns that lifetime. attachPreview must not allocate an editing owner.
     * renderedSource returns the immutable version actually admitted by that projection.
     */
    public interface Views<P> {
        PresentationId id(P view);
        dev.tuink.editor.document.PresentationGroupId group(P view);
        EditorWorkspace.Editing editing(P view);
        ViewId editingViewId(P view);
        DocumentPreview preview(P view);
        P replacement(P source);
        void replacement(P source, P preview);
        long generation(P view);
        void generation(P source, long generation);
        boolean sameViewState(P left, P right);
        void suspendPreview(P source);
        void closeState(P source);
        void closePreview(P preview);
        FrozenDocumentSource renderedSource(P preview);
        boolean dirty(P source);
        P rehome(P source, PresentationId id, dev.tuink.editor.document.PresentationGroupId group, P stateOwner);
        P grouped(P source, dev.tuink.editor.document.PresentationGroupId group);
        P attachPreview(DocumentPreview model, P stateOwner);
    }
    private final Views<P> views;
    public WorkspaceWorkflow(Views<P> views) { this.views = Objects.requireNonNull(views); }
    private dev.tuink.editor.session.document.EditorDocumentSession document(P source) { return views.editing(source).document(); }
    private ViewId viewId(P source) { return views.editing(source).viewId(); }

    public void activate(int nextActiveTabIndex) {
        int index = Math.max(0, Math.min(nextActiveTabIndex, sources().size() - 1));
        showSource(viewId(sources().get(index)));
        workspace.selectIndex(index);
    }

    public void addNewTabAndActivate(P tab) {
        var next = new ArrayList<>(workspace.presentations());
        next.add(sourcePresentation(tab));
        workspace.replacePresentations(next, views.id(tab));
    }

    public void addAll(List<? extends P> tabs) {
        var next = new ArrayList<>(workspace.presentations());
        for (var tab : tabs) next.add(sourcePresentation(tab));
        var active = workspace.activePresentation();
        workspace.replacePresentations(next, active == null ? null : active.id());
    }

    private EditorWorkspace.Presentation<P> sourcePresentation(P tab) {
        return new EditorWorkspace.Presentation<>(views.id(tab), views.group(tab),
            Objects.requireNonNull(views.editing(tab), "Expected an editing view"), tab);
    }

    public List<P> sources() {
        return java.util.Collections.unmodifiableList(new java.util.AbstractList<>() {
            @Override public P get(int index) { return workspace.entries().get(index).attachment(); }
            @Override public int size() { return workspace.entries().size(); }
        });
    }
    private P visible(P attachment) {
        return views.editing(attachment) != null && views.replacement(attachment) != null
            ? views.replacement(attachment) : attachment;
    }
    public List<P> presentations() {
        return java.util.Collections.unmodifiableList(new java.util.AbstractList<>() {
            @Override public P get(int index) { return visible(workspace.presentationAttachments().get(index)); }
            @Override public int size() { return workspace.presentationAttachments().size(); }
        });
    }
    public P activePresentation() { return visible(workspace.activePresentation().attachment()); }
    public int activePresentationIndex() { return workspace.activePresentationIndex(); }
    public void activatePresentation(int index) { workspace.selectPresentationIndex(index); }
    public boolean activatePresentation(PresentationId id) {
        if (workspace.find(id) == null) return false;
        workspace.select(id); return true;
    }

    /** Reorders presentations without changing document/view identity or active selection. */
    public boolean movePresentation(PresentationId source, int insertionIndex) {
        int from = workspace.indexOf(source);
        int size = workspace.presentations().size();
        if (from < 0 || insertionIndex < 0 || insertionIndex > size) return false;
        int destination = insertionIndex > from ? insertionIndex - 1 : insertionIndex;
        if (from == destination) return false;
        var next = new ArrayList<>(workspace.presentations());
        var moved = next.remove(from);
        next.add(destination, moved);
        workspace.replacePresentations(next, workspace.activePresentation().id());
        return true;
    }
    public P source(ViewId viewId) {
        var entry = workspace.find(viewId);
        return entry == null ? null : entry.attachment();
    }
    public P active() {
        var tab = activePresentation();
        return views.editingViewId(tab) == null ? null : source(views.editingViewId(tab));
    }
    public ViewId activeViewId() { return active() == null ? null : viewId(active()); }
    public P previewFor(ViewId viewId) {
        P source = source(viewId);
        if (source == null) return null;
        for (var tab : presentations()) {
            if (views.preview(tab) != null && views.preview(tab).source() instanceof DocumentPreview.LiveSource live
                && live.documentId().equals(document(source).documentId())) return tab;
        }
        return null;
    }
    /** Unlike the document-wide previewFor lookup, require this specific editing view. */
    public P linkedPreview(ViewId viewId) {
        P preview = previewFor(viewId);
        return preview != null && ((DocumentPreview.LiveSource) views.preview(preview).source()).viewId().equals(viewId) ? preview : null;
    }
    public void addPreview(P preview, ViewId sourceView) {
        P editor = Objects.requireNonNull(source(sourceView));
        if (previewFor(sourceView) != null) throw new IllegalStateException("Preview already exists");
        workspace.insert(workspace.indexOf(views.id(editor)) + 1,
            new EditorWorkspace.Presentation<>(views.id(preview), views.group(preview),
                EditorWorkspace.Projection.INSTANCE, preview), false);
    }
    public void addStandalonePreview(P preview) {
        if (!(views.preview(preview).source() instanceof DocumentPreview.ClosedSnapshot)) throw new IllegalArgumentException("Standalone Preview requires an admitted snapshot");
        addProjection(preview);
    }
    public void addProjection(P tab) {
        if (views.editing(tab) != null) throw new IllegalArgumentException("An editing view requires document membership");
        workspace.insert(workspace.presentations().size(),
            new EditorWorkspace.Presentation<>(views.id(tab), views.group(tab), EditorWorkspace.Projection.INSTANCE, tab), false);
    }
    public void updatePreview(P preview) {
        if (views.preview(preview).replacesSource()) {
            P owner = Objects.requireNonNull(source(((DocumentPreview.LiveSource) views.preview(preview).source()).viewId()));
            if (views.replacement(owner) == null || !views.id(owner).equals(views.id(preview)))
                throw new IllegalStateException("Replacement Preview is no longer visible");
            views.replacement(owner, preview);
            views.generation(owner, views.generation(preview));
        } else workspace.updatePresentationAttachment(views.id(preview), preview);
    }
    public void showPreview(P preview, ViewId viewId) {
        P owner = Objects.requireNonNull(source(viewId));
        if (!views.preview(preview).replacesSource() || !views.id(preview).equals(views.id(owner))
            || !views.sameViewState(preview, owner) || !(views.preview(preview).source() instanceof DocumentPreview.LiveSource live)
            || !live.viewId().equals(viewId)) throw new IllegalArgumentException("Preview must belong to this editing slot");
        views.generation(owner, views.generation(preview));
        views.replacement(owner, preview);
    }
    public boolean showSource(ViewId viewId) {
        P owner = source(viewId);
        if (owner == null || views.replacement(owner) == null) return false;
        var preview = views.replacement(owner);
        views.suspendPreview(owner);
        views.generation(owner, Math.incrementExact(Math.max(views.generation(owner), views.generation(preview))));
        views.replacement(owner, null);
        return true;
    }
    public int presentationIndex(ViewId viewId) {
        P owner = source(viewId);
        return owner == null ? -1 : workspace.indexOf(views.id(owner));
    }
    public void removePresentation(PresentationId id) {
        P visible = presentation(id);
        if (views.preview(visible) != null && views.preview(visible).replacesSource()) remove(((DocumentPreview.LiveSource) views.preview(visible).source()).viewId());
        else workspace.removePresentation(id);
    }
    public P presentation(PresentationId id) {
        var entry = workspace.find(id); return entry == null ? null : visible(entry.attachment());
    }

    public int indexOf(ViewId viewId) { return workspace.indexOf(viewId); }

    /** Closing Source leaves its live document owned by the remaining Preview's one visible slot. */
    public boolean retainSourceInPreview(ViewId viewId) {
        P editor = source(viewId);
        if (editor == null || views.replacement(editor) != null) return false;
        P preview = linkedPreview(viewId);
        if (preview == null) return false;
        P owner = views.rehome(editor, views.id(preview), views.group(preview), preview);
        var replacement = views.attachPreview(DocumentPreview.replacing(views.id(owner), views.group(owner), document(owner).documentId(), viewId(owner), views.generation(preview)), owner);
        views.generation(owner, views.generation(preview));
        views.replacement(owner, replacement);
        var next = new ArrayList<EditorWorkspace.Presentation<P>>();
        for (var item : workspace.presentations()) {
            if (item.id().equals(views.id(editor))) continue;
            next.add(item.id().equals(views.id(preview)) ? sourcePresentation(owner) : item);
        }
        PresentationId active = workspace.activePresentation().id();
        workspace.replacePresentations(next, active.equals(views.id(editor)) ? views.id(owner) : active);
        views.closeState(editor);
        return true;
    }

    public void remove(ViewId viewId) {
        P editor = source(viewId);
        if (editor == null) return;
        if (views.replacement(editor) != null) {
            views.replacement(editor, null);
            workspace.remove(viewId); return;
        }
        P preview = linkedPreview(viewId);
        if (preview == null) { workspace.remove(viewId); return; }
        var captured = views.renderedSource(preview);
        var current = document(editor).freezeSource();
        var frozen = views.attachPreview(views.preview(preview).freeze(captured.withBinding(current.binding(), current.reopenMode()),
            views.dirty(editor) || captured.text().revision() != current.text().revision()), preview);
        var checkpoints = document(editor).localHistory();
        if (checkpoints != null) ((DocumentPreview.ClosedSnapshot) views.preview(frozen).source()).subject().localHistory().inherit(checkpoints);
        var next = new ArrayList<EditorWorkspace.Presentation<P>>();
        for (var item : workspace.presentations()) {
            if (item.id().equals(views.id(editor))) continue;
            next.add(item.id().equals(views.id(preview))
                ? new EditorWorkspace.Presentation<>(views.id(frozen), views.group(frozen),
                    EditorWorkspace.Projection.INSTANCE, frozen) : item);
        }
        var active = workspace.activePresentation().id();
        workspace.replacePresentations(next, active.equals(views.id(editor)) ? views.id(frozen) : active);
    }

    public P linkPreview(P preview, P editor) { return linkPreview(preview, editor, true); }

    public P replacePreviewWithSource(P preview, P editor, boolean activate) {
        if (!(views.preview(preview).source() instanceof DocumentPreview.ClosedSnapshot)) throw new IllegalArgumentException("Expected a closed snapshot");
        inheritPreviewHistory(preview, editor);
        showSource(viewId(editor));
        PresentationId selected = workspace.activePresentation().id();
        P owner = views.rehome(editor, views.id(preview), views.group(preview), editor);
        views.generation(owner, Math.incrementExact(Math.max(views.generation(owner), views.generation(preview))));
        var next = new ArrayList<EditorWorkspace.Presentation<P>>();
        for (var item : workspace.presentations()) {
            if (item.id().equals(views.id(editor))) continue;
            next.add(item.id().equals(views.id(preview)) ? sourcePresentation(owner) : item);
        }
        workspace.replacePresentations(next, activate || selected.equals(views.id(editor)) ? views.id(owner) : selected);
        return owner;
    }

    public P linkPreview(P preview, P editor, boolean activate) {
        PresentationId selected = workspace.activePresentation().id();
        P existing = previewFor(viewId(editor));
        if (existing != null && !views.id(existing).equals(views.id(preview))) {
            P paired = Objects.requireNonNull(source(((DocumentPreview.LiveSource) views.preview(existing).source()).viewId()));
            workspace.removePresentation(views.id(preview));
            if (activate) activate(viewId(paired));
            views.closePreview(preview);
            return paired;
        }
        inheritPreviewHistory(preview, editor);
        P grouped = views.grouped(editor, views.group(preview));
        P linked = views.attachPreview(views.preview(preview).relink(document(grouped).documentId(), viewId(grouped), views.group(grouped)), preview);
        var next = new ArrayList<EditorWorkspace.Presentation<P>>();
        for (var item : workspace.presentations()) {
            if (item.id().equals(views.id(editor))) continue;
            if (item.id().equals(views.id(preview))) {
                next.add(sourcePresentation(grouped));
                next.add(new EditorWorkspace.Presentation<>(views.id(linked), views.group(linked),
                    EditorWorkspace.Projection.INSTANCE, linked));
            } else next.add(item);
        }
        workspace.replacePresentations(next, activate ? views.id(grouped) : selected);
        return grouped;
    }

    private void inheritPreviewHistory(P preview, P editor) {
        if (views.preview(preview).source() instanceof DocumentPreview.ClosedSnapshot frozen) {
            var history = document(editor).localHistory();
            if (history != null) history.inherit(frozen.subject().localHistory());
        }
    }

    public boolean hasOtherViews(ViewId viewId) {
        var entry = workspace.find(viewId);
        return entry != null && workspace.entries().stream()
            .anyMatch(other -> other.document() == entry.document() && !other.viewId().equals(viewId));
    }

    public boolean canClose(ViewId viewId) {
        var entry = workspace.find(viewId);
        return entry != null && (!entry.document().io().busy() || hasOtherViews(viewId));
    }

    public boolean activate(ViewId viewId) {
        if (workspace.find(viewId) == null) return false;
        showSource(viewId);
        workspace.select(viewId);
        return true;
    }

    public void update(P tab) { workspace.updateAttachment(viewId(tab), tab); }

    public void replace(int index, P replacement) {
        P old = sources().get(index);
        if (views.replacement(old) != null) showSource(viewId(old));
        P preview = linkedPreview(viewId(old));
        P grouped = preview == null ? replacement : views.grouped(replacement, views.group(old));
        var next = new ArrayList<EditorWorkspace.Presentation<P>>();
        for (var item : workspace.presentations()) {
            if (item.id().equals(views.id(old))) next.add(sourcePresentation(grouped));
            else if (preview != null && item.id().equals(views.id(preview))) {
                P linked = views.attachPreview(views.preview(preview).relink(document(grouped).documentId(), viewId(grouped), views.group(grouped)), preview);
                next.add(new EditorWorkspace.Presentation<>(views.id(linked), views.group(linked),
                    EditorWorkspace.Projection.INSTANCE, linked));
            } else next.add(item);
        }
        var selected = workspace.activePresentation().id();
        workspace.replacePresentations(next, selected.equals(views.id(old)) ? views.id(grouped) : selected);
    }

    public int activeTabIndex() {
        ViewId view = activeViewId();
        return view == null ? -1 : workspace.indexOf(view);
    }

}
