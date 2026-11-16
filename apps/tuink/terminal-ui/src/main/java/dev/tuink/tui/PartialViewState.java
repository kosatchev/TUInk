package dev.tuink.tui;

import dev.tuiframe.widget.TextField;

/** A tab's partial search survives admission without changing its captured scope. */
final class PartialViewState implements AutoCloseable {
    final OpeningPreviewView view = new OpeningPreviewView();
    final PartialSearchController search = new PartialSearchController();
    final SearchHitProjection projection = new SearchHitProjection();
    final TextField query = new TextField();
    boolean searchOpen;
    boolean admitted;
    dev.tuink.editor.document.ViewId owner;
    long revision;
    Object resource;

    PartialViewState(Runnable wakeup) { view.wakeup(wakeup); search.wakeup(wakeup); projection.wakeup(wakeup); }
    @Override public void close() { search.close(); projection.close(); view.close(); }
}
