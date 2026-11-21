package dev.tuink.tui;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/** Independent immutable comparison, with its own focus, row selection, search and viewport. */
final class DiffTab implements WindowTab {
    private final PresentationId id = new PresentationId(java.util.UUID.randomUUID().toString());
    private final PresentationGroupId group = new PresentationGroupId(java.util.UUID.randomUUID().toString());
    private final TabUiState ui = new TabUiState();
    final RepositoryComparison.Snapshot snapshot;
    final long repositoryGeneration;
    boolean contextCurrent = true;
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    private final Consumer<String> copy;
    private final Consumer<DiffTab> reveal;
    private ListView.State state;
    private int left;
    private boolean allSelected;
    boolean queryFocused;
    Placement placement;

    DiffTab(RepositoryComparison.Snapshot snapshot, long repositoryGeneration, Consumer<String> copy, Consumer<DiffTab> reveal) {
        this.snapshot = snapshot; this.repositoryGeneration = repositoryGeneration; this.copy = copy; this.reveal = reveal;
        int first = snapshot.hunks().isEmpty() ? 0 : snapshot.hunks().getFirst() + 1;
        state = new ListView.State(first, 0);
    }
    @Override public PresentationId presentationId() { return id; }
    @Override public PresentationGroupId groupId() { return group; }
    @Override public TabUiState uiState() { return ui; }
    @Override public String qualifier() { return "Diff · " + snapshot.request().kind().label(); }
    @Override public Path captionPath() {
        return snapshot.source() != null ? Path.of(URI.create(snapshot.source().uri()))
            : snapshot.request().entry().path().utf8().map(Path.of(URI.create(snapshot.request().location().workTree()))::resolve).orElse(null);
    }
    boolean searchOpen() { return ui.projectionSearch; }
    RepositoryComparison.Row selected() { return snapshot.rows().get(Math.max(0, Math.min(state.selectedIndex(), snapshot.rows().size() - 1))); }
    @Override public PresentationCommands commands() {
        return new PresentationCommands(action -> {
            if (action == PresentationCommands.CopyAction.SELECT_ALL) allSelected = true;
            else copy.accept(copiedText());
        }, action -> {
            switch (action) {
                case OPEN -> { ui.projectionSearch = true; queryFocused = true; query.selectAll(); }
                case CLOSE -> { ui.projectionSearch = false; queryFocused = false; }
                case NEXT -> find(false);
                case PREVIOUS -> find(true);
            }
        }, null, null, snapshot.source() == null ? null : () -> reveal.accept(this), null);
    }
    String copiedText() { return allSelected ? String.join("\n", snapshot.rows().stream().map(RepositoryComparison.Row::label).toList()) : selected().label(); }
    void nextHunk(boolean reverse) {
        var hunks = snapshot.hunks(); if (hunks.isEmpty()) return;
        int target = reverse ? hunks.getLast() : hunks.getFirst();
        if (reverse) { for (int i = hunks.size() - 1; i >= 0; i--) if (hunks.get(i) + 1 < state.selectedIndex()) { target = hunks.get(i); break; } }
        else for (int hunk : hunks) if (hunk + 1 > state.selectedIndex()) { target = hunk; break; }
        select(Math.min(snapshot.rows().size() - 1, target + 1));
    }
    void find(boolean reverse) {
        if (query.text().isEmpty()) return;
        String needle = query.text().toLowerCase(Locale.ROOT); int count = snapshot.rows().size();
        for (int offset = 1; offset <= count; offset++) {
            int row = Math.floorMod(state.selectedIndex() + (reverse ? -offset : offset), count);
            if (snapshot.rows().get(row).label().toLowerCase(Locale.ROOT).contains(needle)) { select(row); return; }
        }
    }
    private void select(int row) { allSelected = false; state = new ListView.State(row, Math.max(0, row - 2)); }
    void scroll(TuiInputEvent event) { if (placement != null) placement.handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds()))); }
    String status() { return snapshot.request().kind().label() + (contextCurrent ? " · saved data · " : " · repository context changed · ")
        + (state.selectedIndex() + 1) + "/" + snapshot.rows().size()
        + (allSelected ? " · all rows selected" : "") + " · Enter Source · Alt+↑/↓ change · Ctrl+F Find"
        + (snapshot.detailLimited() ? " · detail limited" : ""); }
    Placement prepare(Rect bounds, boolean focused) {
        Rect searchBounds = searchOpen() && bounds.height() > 1 ? new Rect(bounds.x(), bounds.y(), bounds.width(), 1) : new Rect(0, 0, 0, 0);
        Rect body = new Rect(bounds.x(), bounds.y() + searchBounds.height(), bounds.width(), Math.max(0, bounds.height() - searchBounds.height()));
        var list = new ListView(snapshot.rows().size(), row -> CellText.clip(snapshot.rows().get(row).label(), left, Math.max(0, body.width() - 1)), state).layout(body);
        state = list.state();
        placement = new Placement(bounds, list, OpeningFrameComposition.prepareSearch(searchBounds, query,
            "Enter next · Esc close", focused && queryFocused), focused);
        return placement;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        final ListView.Placement list;
        final OpeningFrameComposition.SearchLine search;
        private final boolean focused;
        Placement(Rect bounds, ListView.Placement list, OpeningFrameComposition.SearchLine search, boolean focused) {
            this.bounds = bounds; this.list = list; this.search = search; this.focused = focused;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            list.paint(canvas, theme, new WidgetState(focused && !queryFocused, widget.enabled()));
            if (allSelected) {
                var style = ControlStyles.listSelection(theme, new WidgetState(focused, true));
                Rect body = list.contentBounds();
                for (int y = 0; y < body.height() && state.firstVisibleIndex() + y < snapshot.rows().size(); y++) {
                    canvas.fill(new Rect(body.x(), body.y() + y, body.width(), 1), style);
                    CellText.drawClipped(canvas, body.x(), body.y() + y, CellText.clip(snapshot.rows().get(state.firstVisibleIndex() + y).label(), left, body.width()), style, body.width());
                }
            }
            if (search != null) {
                CellText.drawClipped(canvas, search.labelBounds().x(), search.labelBounds().y(), "Find: ", theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.labelBounds().width());
                search.field().paint(canvas, theme, new WidgetState(focused && queryFocused, true));
                CellText.drawClipped(canvas, search.hintBounds().x(), search.hintBounds().y(), search.hint(), theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.hintBounds().width());
            }
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (event instanceof KeyStroke key && key.modifiers().contains(KeyStroke.Modifier.ALT)
                && (key.key() == KeyStroke.Key.ARROW_UP || key.key() == KeyStroke.Key.ARROW_DOWN)) {
                nextHunk(key.key() == KeyStroke.Key.ARROW_UP); return InteractionResult.handled();
            }
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS && bounds.contains(pointer.column(), pointer.row())) {
                queryFocused = search != null && search.field().bounds().contains(pointer.column(), pointer.row());
            }
            if (search != null && queryFocused) {
                if (event instanceof TextInput text && text.text().length() + query.length() > 4096
                    || event instanceof PasteEvent paste && (paste.truncated() || paste.text().length() + query.length() > 4096)) return InteractionResult.handled();
                if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ENTER) { find(false); queryFocused = false; return InteractionResult.handled(); }
                var result = search.field().handle(event, context);
                if (result.consumed()) return new InteractionResult<>(true, result.focusRequest(), java.util.Optional.empty(), result.pointerCaptureRequest());
            }
            if (event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ARROW_LEFT || key.key() == KeyStroke.Key.ARROW_RIGHT)) {
                left = Math.max(0, Math.min(65536, left + (key.key() == KeyStroke.Key.ARROW_LEFT ? -8 : 8))); return InteractionResult.handled();
            }
            var result = list.handle(event, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) { state = changed.state(); allSelected = false; }
                else if (action instanceof ListView.ItemPressed pressed) { state = pressed.state(); allSelected = false; }
                else if (action instanceof ListView.Activated) reveal.accept(DiffTab.this);
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return list.pointerCaptureActive() || search != null && search.field().pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = list.cancelPointerCapture(reason);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            if (search != null) search.field().cancelPointerCapture(reason);
            return result;
        }
    }
}
