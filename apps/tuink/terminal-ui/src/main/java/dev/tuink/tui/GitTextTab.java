package dev.tuink.tui;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.Locale;
import java.util.function.Consumer;

/** Shared text/list surface for read-only Git projections; no editing document or save owner. */
abstract class GitTextTab implements WindowTab {
    private final PresentationId id = new PresentationId(java.util.UUID.randomUUID().toString());
    private final PresentationGroupId group = new PresentationGroupId(java.util.UUID.randomUUID().toString());
    private final TabUiState ui = new TabUiState();
    final long repositoryGeneration;
    boolean contextCurrent = true;
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    private final Consumer<String> copy;
    private ListView.State state;
    private int left;
    private boolean allSelected;
    boolean queryFocused;
    Placement placement;

    GitTextTab(long repositoryGeneration, Consumer<String> copy) {
        this.repositoryGeneration = repositoryGeneration; this.copy = copy; state = ListView.State.initial();
    }
    abstract int rowCount();
    abstract String rowLabel(int index);
    abstract String status();
    String copyRow(int index) { return rowLabel(index); }
    String copyAll() { return String.join("\n", java.util.stream.IntStream.range(0, rowCount()).mapToObj(this::copyRow).toList()); }
    boolean canActivate() { return false; }
    boolean doubleClickActivates() { return false; }
    void activate(int index) {}
    boolean escape() { return false; }
    void nextHunk(boolean reverse) {}
    boolean extraInput(TuiInputEvent event) { return false; }
    PresentationCommands.RevealSource sourcePort() { return null; }
    record Tool(String label, Runnable action) {}
    java.util.List<Tool> tools() { return java.util.List.of(); }
    private long contentEpoch;
    long epoch() { return contentEpoch; }
    private int pressed = -1;
    private long pressedAt;
    int selectedIndex() { return state.selectedIndex(); }
    String positionStatus() { return (selectedIndex() + 1) + "/" + rowCount() + (allSelected ? " · all rows selected" : ""); }
    void resetRows(int selected) { contentEpoch++; pressed = -1; allSelected = false; left = 0; state = new ListView.State(selected, 0); }
    @Override public PresentationId presentationId() { return id; }
    @Override public PresentationGroupId groupId() { return group; }
    @Override public TabUiState uiState() { return ui; }
    boolean searchOpen() { return ui.projectionSearch; }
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
        }, null, null, sourcePort(), canActivate() ? () -> activate(selectedIndex()) : null, null);
    }
    String copiedText() { return allSelected ? copyAll() : rowCount() == 0 ? "" : copyRow(Math.max(0, Math.min(selectedIndex(), rowCount() - 1))); }
    void find(boolean reverse) {
        if (query.text().isEmpty()) return;
        String needle = query.text().toLowerCase(Locale.ROOT); int count = rowCount();
        for (int offset = 1; offset <= count; offset++) {
            int row = Math.floorMod(state.selectedIndex() + (reverse ? -offset : offset), count);
            if (rowLabel(row).toLowerCase(Locale.ROOT).contains(needle)) { select(row); return; }
        }
    }
    void select(int row) { allSelected = false; state = new ListView.State(row, Math.max(0, row - 2)); }
    void scroll(TuiInputEvent event) { if (placement != null) placement.handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds()))); }
    Placement prepare(Rect bounds, boolean focused) {
        var toolButtons = new java.util.ArrayList<ToolButton>();
        int toolbar = !tools().isEmpty() && bounds.height() > 2 ? 1 : 0, x = bounds.x();
        if (toolbar > 0) for (var tool : tools()) {
            int width = tool.label().length() + 2;
            if (x + width > bounds.rightExclusive()) break;
            toolButtons.add(new ToolButton(new Button(tool.label()).layout(new Rect(x, bounds.y(), width, 1)), tool.action())); x += width + 1;
        }
        Rect textBounds = new Rect(bounds.x(), bounds.y() + toolbar, bounds.width(), Math.max(0, bounds.height() - toolbar));
        Rect searchBounds = searchOpen() && textBounds.height() > 1 ? new Rect(textBounds.x(), textBounds.y(), textBounds.width(), 1) : new Rect(0, 0, 0, 0);
        Rect body = new Rect(textBounds.x(), textBounds.y() + searchBounds.height(), textBounds.width(), Math.max(0, textBounds.height() - searchBounds.height()));
        var list = new ListView(rowCount(), row -> CellText.clip(rowLabel(row), left, Math.max(0, body.width() - 1)), state).layout(body);
        state = list.state();
        placement = new Placement(bounds, list, OpeningFrameComposition.prepareSearch(searchBounds, query,
            "Enter next · Esc close", focused && queryFocused), focused, java.util.List.copyOf(toolButtons), contentEpoch);
        return placement;
    }
    private record ToolButton(PlacedInteractiveWidget<Button.Action> view, Runnable action) {}
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        final ListView.Placement list;
        final OpeningFrameComposition.SearchLine search;
        private final boolean focused;
        private final java.util.List<ToolButton> tools;
        private final long epoch;
        Placement(Rect bounds, ListView.Placement list, OpeningFrameComposition.SearchLine search, boolean focused, java.util.List<ToolButton> tools, long epoch) {
            this.bounds = bounds; this.list = list; this.search = search; this.focused = focused; this.tools = tools; this.epoch = epoch;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            for (var tool : tools) tool.view().paint(canvas, theme, new WidgetState(false, widget.enabled()));
            list.paint(canvas, theme, new WidgetState(focused && !queryFocused, widget.enabled()));
            if (allSelected) {
                var style = ControlStyles.listSelection(theme, new WidgetState(focused, true));
                Rect body = list.contentBounds();
                for (int y = 0; y < body.height() && state.firstVisibleIndex() + y < rowCount(); y++) {
                    canvas.fill(new Rect(body.x(), body.y() + y, body.width(), 1), style);
                    CellText.drawClipped(canvas, body.x(), body.y() + y, CellText.clip(rowLabel(state.firstVisibleIndex() + y), left, body.width()), style, body.width());
                }
            }
            if (search != null) {
                CellText.drawClipped(canvas, search.labelBounds().x(), search.labelBounds().y(), "Find: ", theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.labelBounds().width());
                search.field().paint(canvas, theme, new WidgetState(focused && queryFocused, true));
                CellText.drawClipped(canvas, search.hintBounds().x(), search.hintBounds().y(), search.hint(), theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.hintBounds().width());
            }
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (epoch != contentEpoch) return InteractionResult.handled();
            if (event instanceof PointerEvent) for (var tool : tools) {
                var result = tool.view().handle(event, context);
                if (result.output().isPresent()) { tool.action().run(); return InteractionResult.handled(); }
            }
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
            if (!queryFocused && extraInput(event)) return InteractionResult.handled();
            if (event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ARROW_LEFT || key.key() == KeyStroke.Key.ARROW_RIGHT)) {
                left = Math.max(0, Math.min(65536, left + (key.key() == KeyStroke.Key.ARROW_LEFT ? -8 : 8))); return InteractionResult.handled();
            }
            TuiInputEvent listEvent = event;
            if (event instanceof KeyStroke key && key.modifiers().equals(java.util.Set.of(KeyStroke.Modifier.CTRL))
                && (key.key() == KeyStroke.Key.HOME || key.key() == KeyStroke.Key.END)) listEvent = KeyStroke.of(key.key());
            var result = list.handle(listEvent, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) { state = changed.state(); allSelected = false; }
                else if (action instanceof ListView.ItemPressed item) {
                    state = item.state(); allSelected = false; long now = System.nanoTime();
                    if (pressed == item.itemIndex() && now - pressedAt < 400_000_000L) { pressed = -1; if (canActivate() && doubleClickActivates()) activate(item.itemIndex()); }
                    else { pressed = item.itemIndex(); pressedAt = now; }
                } else if (action instanceof ListView.Activated && canActivate()) activate(selectedIndex());
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return list.pointerCaptureActive() || search != null && search.field().pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = list.cancelPointerCapture(reason);
            if (epoch == contentEpoch) result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            if (search != null) search.field().cancelPointerCapture(reason);
            return result;
        }
    }
    static String safeText(String text) {
        var safe = new StringBuilder();
        text.codePoints().forEach(value -> {
            if (value == '\t') safe.append("\\t");
            else if (Character.isISOControl(value) || value == 0x2028 || value == 0x2029) safe.append(String.format("\\u%04x", value));
            else safe.appendCodePoint(value);
        });
        return safe.toString();
    }
}
