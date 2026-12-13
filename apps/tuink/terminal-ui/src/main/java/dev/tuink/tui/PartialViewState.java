package dev.tuink.tui;

import dev.tuiframe.widget.TextField;

/** A tab's partial search survives admission without changing its captured scope. */
final class PartialViewState implements AutoCloseable {
    record ReadyDocument(dev.tuink.editor.document.ViewId owner, long revision, Object resource) {}
    final OpeningPreviewView view = new OpeningPreviewView();
    final PartialSearchController search = new PartialSearchController();
    final SearchHitProjection projection = new SearchHitProjection();
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    boolean searchOpen;
    private ReadyDocument readyDocument;
    private boolean closed;

    PartialViewState(Runnable wakeup) { view.wakeup(wakeup); search.wakeup(wakeup); projection.wakeup(wakeup); }
    ReadyDocument readyDocument() { return readyDocument; }
    boolean admitted() { return readyDocument != null; }
    void admit(dev.tuink.editor.document.ViewId owner, long revision, Object resource) {
        if (closed) throw new IllegalStateException("Partial view is closed");
        readyDocument = new ReadyDocument(java.util.Objects.requireNonNull(owner), revision, resource);
    }
    @Override public void close() {
        if (closed) return;
        closed = true; readyDocument = null;
        search.close(); projection.close(); view.close();
    }
}
