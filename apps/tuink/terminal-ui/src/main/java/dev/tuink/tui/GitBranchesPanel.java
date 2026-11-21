package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import dev.tuink.tui.GitHistoryTree.Kind;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Narrow repository tree and branch comparisons. Layout and paint only use immutable snapshots. */
final class GitBranchesPanel {
    final TextField filter = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    final GitHistoryTree tree = new GitHistoryTree();
    private Comparison comparison;
    private ListView.State fileState = ListView.State.initial();
    private String unavailable = "Reading repository…", error = "";
    private boolean catalogRequested, loading, busy;
    boolean filterFocused;
    private long generation = Long.MIN_VALUE, epoch;
    private int pressed = -1;
    private long pressedAt;
    private Consumer<ComparisonRequest> choose = ignored -> {};
    private Consumer<FileRequest> open = ignored -> {};
    private Consumer<RepositoryHistory.CommitRequest> commit = ignored -> {};
    Placement placement;

    void onCompare(Consumer<ComparisonRequest> callback) { choose = callback; }
    void onOpen(Consumer<FileRequest> callback) { open = callback; }
    void onCommit(Consumer<RepositoryHistory.CommitRequest> callback) { commit = callback; }
    long epoch() { return epoch; }
    boolean catalogRequested() { return catalogRequested; }
    boolean loading() { return loading; }
    boolean historyRequested() { return comparison == null && tree.requestReady(); }
    long historyEpoch() { return tree.historyEpoch(); }
    RepositoryHistory.PageRequest takeHistoryRequest() { return tree.takeRequest(); }
    void accept(RepositoryHistory.Page page) { tree.accept(page); epoch++; pressed = -1; }
    void historyFailure(String text) { tree.failure(text); epoch++; }
    void historyCancelled(long captured) { if (tree.historyEpoch() == captured) { tree.cancelled(); epoch++; } }
    void showHistory() { comparison = null; filterFocused = false; tree.showSelection(); epoch++; }
    void context(long value) {
        if (generation == value) return;
        generation = value; epoch++; tree.clear(); comparison = null; filter.set(""); filterFocused = false;
        fileState = ListView.State.initial(); unavailable = "Reading repository…"; error = "";
        loading = busy = false; pressed = -1; catalogRequested = true;
    }
    void requestCatalog() { epoch++; comparison = null; tree.refresh(); error = ""; busy = false; catalogRequested = true; pressed = -1; }
    void catalogStarted() { catalogRequested = false; loading = true; error = ""; }
    void unavailable(String text) { catalogRequested = loading = busy = false; unavailable = text; error = ""; }
    void accept(Catalog catalog) { tree.accept(catalog); loading = busy = false; error = unavailable = ""; epoch++; }
    void accept(Comparison value) {
        comparison = value; filterFocused = false; loading = busy = false; error = "";
        fileState = new ListView.State(value.changes().isEmpty() ? -1 : 0, 0); epoch++; pressed = -1;
    }
    void failure(String text) { loading = busy = false; catalogRequested = false; error = text; epoch++; }
    void busy() { busy = true; error = ""; }
    void cancelled() { loading = busy = false; }
    void focusFilter() { if (comparison != null) escape(); filterFocused = true; filter.selectAll(); epoch++; }
    TextField focusedField() { return filterFocused && placement != null && placement.field != null ? filter : null; }
    boolean escape() {
        if (filterFocused) { filterFocused = false; epoch++; return true; }
        if (comparison != null) { comparison = null; epoch++; return true; }
        if (tree.active() != null) { tree.collapse(); epoch++; return true; }
        return false;
    }
    void changed() { tree.filter(filter.text()); epoch++; pressed = -1; error = ""; }
    RepositoryHistory.Target historyTarget() { return tree.selectedTarget(); }
    String selectionStatus() {
        if (!error.isEmpty()) return error;
        if (!tree.error().isEmpty()) return tree.error();
        if (loading) return "Reading branches and tags…";
        if (busy) return "Reading comparison…";
        if (comparison != null) return comparison.request().label() + " · base " + shortId(comparison.baseObject()) + " · Enter Diff · Esc tree";
        var row = tree.selectedRow(); if (row == null) return unavailable;
        if (row.commit() != null) {
            var value = row.commit().commit();
            return value.objectId() + " · " + GitPath.display(value.subject()) + " · " + GitPath.display(value.author())
                + " · " + GitPath.display(value.authoredAt()) + (row.suffix().isEmpty() ? "" : " · " + row.suffix()) + " · Enter files · Left tree";
        }
        Ref ref = tree.selectedBranch();
        if (ref != null) {
            String upstream = switch (ref.tracking()) {
                case NONE -> "no upstream"; case GONE -> "upstream gone: " + GitPath.display(ref.upstream());
                case KNOWN -> GitPath.display(ref.upstream()) + " ↑" + ref.ahead() + " ↓" + ref.behind();
            };
            return GitPath.display(ref.name()) + " · " + shortId(ref.objectId()) + " · " + GitPath.display(ref.subject())
                + " · " + upstream + " · Enter history · C compare · B merge base";
        }
        String label = row.kind() == Kind.SOURCE && row.source().all() ? tree.selectedTarget().label() : row.text();
        return label + (tree.reading() ? " · Reading commits…" : "") + " · Enter expand · S order";
    }
    private void compare(Mode mode) {
        Ref ref = tree.selectedBranch();
        if (ref != null && tree.catalog() != null && !loading && !busy) choose.accept(new ComparisonRequest(tree.catalog().request(), ref, mode));
    }
    private void activate(int index) {
        if (loading || busy) return;
        if (comparison != null) {
            if (index >= 0 && index < comparison.changes().size()) open.accept(new FileRequest(comparison, comparison.changes().get(index)));
            return;
        }
        if (index < 0 || index >= tree.rows().size()) return;
        var row = tree.rows().get(index);
        switch (row.kind()) {
            case GROUP -> tree.toggle(row.group());
            case SOURCE -> tree.open(row.source());
            case COMMIT -> commit.accept(row.commit());
            case MORE -> tree.more();
            default -> { return; }
        }
        if (row.kind() != Kind.COMMIT) epoch++;
        pressed = -1;
    }
    private void right() {
        var row = tree.selectedRow(); if (row == null) return;
        if (row.kind() == Kind.GROUP && tree.expanded(row.group()) || row.kind() == Kind.SOURCE && row.source().equals(tree.active())) {
            int at = tree.selectedIndex() + 1;
            while (at < tree.rows().size() && !tree.rows().get(at).selectable()) at++;
            if (at < tree.rows().size()) {
                var next = tree.rows().get(at);
                if (row.kind() == Kind.GROUP && next.group() == row.group() && next.kind() != Kind.GROUP
                    || row.kind() == Kind.SOURCE && row.source().equals(next.source())) tree.position(at, Math.max(0, at - 2));
            }
        } else activate(tree.selectedIndex());
    }
    private void left() {
        var row = tree.selectedRow(); if (row == null) return;
        if (row.kind() == Kind.COMMIT || row.kind() == Kind.MORE || row.kind() == Kind.SOURCE && row.source().equals(tree.active())) tree.collapse();
        else if (row.kind() == Kind.SOURCE || row.kind() == Kind.GROUP && tree.expanded(row.group())) {
            if (tree.expanded(row.group())) tree.toggle(row.group());
        }
        epoch++; pressed = -1;
    }
    private static String fitEnd(String text, int width) {
        return width <= 0 ? "" : CellText.width(text) <= width ? text : width == 1 ? "…" : CellText.clip(text, 0, width - 1) + "…";
    }
    static String rowText(GitHistoryTree.Row row, int width) {
        if (row.ink() == null) return fitEnd(row.text(), width);
        String prefix = row.ink().text(); int available = Math.max(0, width - prefix.length());
        String suffix = fitEnd(row.suffix(), Math.min(CellText.width(row.suffix()), Math.max(0, available / 2)));
        String text = suffix.isEmpty() ? fitEnd(row.text(), available)
            : CellText.fit(fitEnd(row.text(), Math.max(0, available - CellText.width(suffix) - 1)),
                Math.max(0, available - CellText.width(suffix) - 1)) + " " + suffix;
        return prefix + text;
    }
    private String fileRow(int index) {
        var change = comparison.changes().get(index);
        String path = change.beforePath() != null && change.afterPath() != null && !change.beforePath().equals(change.afterPath())
            ? change.beforePath().label() + " → " + change.afterPath().label() : change.path().label();
        return change.kind().name().charAt(0) + " " + path;
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) {
        boolean compact = bounds.width() < 14 || bounds.height() < 3;
        var headers = new ArrayList<String>();
        if (compact) headers.add("Git tree");
        else if (!error.isEmpty()) headers.add(error);
        else if (loading) headers.add("Reading branches and tags…");
        else if (tree.catalog() == null) headers.add(unavailable);
        if (!compact && comparison != null) {
            headers.add(comparison.request().mode().label()); headers.add("Base: " + shortId(comparison.baseObject()) + " → " + shortId(comparison.targetObject()));
            if (comparison.changes().isEmpty()) headers.add("No changed files");
        }
        boolean searching = !compact && comparison == null && (filterFocused || filter.length() > 0);
        int controls = compact ? 0 : comparison == null ? 1 + (searching ? 1 : 0) : 0;
        var order = controls == 0 ? null : new Button(tree.order() == RepositoryHistory.Order.TOPOLOGICAL ? "Order: Topological" : "Order: By date")
            .layout(new Rect(bounds.x(), bounds.y(), bounds.width(), 1));
        var field = searching ? filter.layout(new Rect(bounds.x() + 6, bounds.y() + 1, Math.max(0, bounds.width() - 6), 1)) : null;
        int countHeaders = Math.min(headers.size(), Math.max(0, bounds.height() - controls - 1));
        Rect body = new Rect(bounds.x(), bounds.y() + controls + countHeaders, bounds.width(), Math.max(0, bounds.height() - controls - countHeaders));
        var capturedRows = tree.rows();
        int count = compact ? 0 : comparison == null ? capturedRows.size() : comparison.changes().size();
        int contentWidth = Math.max(0, body.width() - 1);
        var state = comparison == null ? new ListView.State(tree.selectedIndex(), tree.firstVisible()) : fileState;
        var list = new ListView(count, index -> comparison == null ? rowText(capturedRows.get(index), contentWidth) : fileRow(index), state).layout(body);
        if (comparison == null) tree.position(list.state().selectedIndex(), list.state().firstVisibleIndex()); else fileState = list.state();
        placement = new Placement(bounds, list, field, order, List.copyOf(headers.subList(0, countHeaders)), controls, focused, enabled, compact, epoch, capturedRows);
        return placement;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        private final ListView.Placement list;
        final TextField.Placement field;
        private final PlacedInteractiveWidget<Button.Action> order;
        private final List<String> headers;
        private final int controls;
        private final boolean focused, enabled, compact;
        private final long capturedEpoch;
        private final List<GitHistoryTree.Row> capturedRows;
        Placement(Rect bounds, ListView.Placement list, TextField.Placement field, PlacedInteractiveWidget<Button.Action> order,
            List<String> headers, int controls, boolean focused, boolean enabled, boolean compact, long capturedEpoch, List<GitHistoryTree.Row> rows) {
            this.bounds = bounds; this.list = list; this.field = field; this.order = order; this.headers = headers;
            this.controls = controls; this.focused = focused; this.enabled = enabled; this.compact = compact; this.capturedEpoch = capturedEpoch; capturedRows = rows;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            if (capturedEpoch != epoch) return;
            var normal = theme.resolveStyle(WidgetThemeKeys.LIST_ITEM, theme.resolveStyle(WidgetThemeKeys.MODAL_BODY));
            if (order != null) order.paint(canvas, theme, new WidgetState(false, enabled));
            if (field != null) {
                CellText.drawClipped(canvas, bounds.x(), bounds.y() + 1, "Find:", normal, 6);
                field.paint(canvas, theme, new WidgetState(focused && filterFocused && enabled, enabled));
            }
            for (int i = 0; i < headers.size(); i++) CellText.drawClipped(canvas, bounds.x(), bounds.y() + controls + i, headers.get(i), normal, bounds.width());
            var selectedStyle = ControlStyles.listSelection(theme, new WidgetState(focused && !filterFocused && enabled, enabled));
            list.paint(canvas, theme, new WidgetState(focused && !filterFocused && enabled, enabled));
            if (comparison != null || compact) return;
            int selected = list.state().selectedIndex();
            RepositoryHistory.CommitRequest chosen = selected >= 0 && selected < capturedRows.size() ? capturedRows.get(selected).commit() : null;
            Rect content = list.contentBounds();
            for (int y = 0; y < content.height() && list.state().firstVisibleIndex() + y < capturedRows.size(); y++) {
                int index = list.state().firstVisibleIndex() + y; var row = capturedRows.get(index);
                boolean selectedCommit = chosen != null && chosen.equals(row.commit());
                if (selectedCommit && index != selected) {
                    canvas.fill(new Rect(content.x(), content.y() + y, content.width(), 1), selectedStyle);
                    CellText.drawClipped(canvas, content.x(), content.y() + y, rowText(row, content.width()), selectedStyle, content.width());
                }
                if (row.ink() == null || selectedCommit || index == selected) continue;
                var ink = row.ink();
                for (int x = 0; x < ink.text().length() && x < content.width(); x++) if (ink.text().charAt(x) != ' ') {
                    var accent = theme.resolveStyle(GitGraphStyles.LANES.get(Math.floorMod(ink.colors().get(x), GitGraphStyles.LANES.size())));
                    var fg = accent.fg() == CellColor.DEFAULT ? normal.fg() : accent.fg();
                    canvas.put(content.x() + x, content.y() + y, String.valueOf(ink.text().charAt(x)),
                        new CellStyle(fg, normal.bg(), accent.bold(), accent.underline(), normal.inverse()));
                }
            }
        }
        private ListView.State selectable(ListView.State requested, int direction) {
            if (comparison != null) return requested;
            int at = requested.selectedIndex();
            if (at < 0 || at >= capturedRows.size() || capturedRows.get(at).selectable()) return requested;
            int step = direction > 0 ? 1 : -1, original = at;
            while (at >= 0 && at < capturedRows.size() && !capturedRows.get(at).selectable()) at += step;
            if (at < 0 || at >= capturedRows.size()) {
                at = original; while (at >= 0 && at < capturedRows.size() && !capturedRows.get(at).selectable()) at -= step;
            }
            if (at < 0 || at >= capturedRows.size()) return requested;
            int first = requested.firstVisibleIndex(), height = list.contentBounds().height();
            if (height > 0) first = Math.max(0, at < first ? at : at >= first + height ? at - height + 1 : first);
            return new ListView.State(at, first, requested.drag());
        }
        private void adopt(ListView.State state, int direction) {
            var next = selectable(state, direction);
            if (comparison == null) tree.position(next.selectedIndex(), next.firstVisibleIndex()); else fileState = next;
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (!enabled || compact || capturedEpoch != epoch) return InteractionResult.handled();
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS) {
                if (field != null && field.bounds().contains(pointer.column(), pointer.row())) filterFocused = true;
                else if (list.bounds().contains(pointer.column(), pointer.row())) filterFocused = false;
            }
            if (order != null && event instanceof PointerEvent) {
                var result = order.handle(event, context);
                if (result.output().isPresent()) { tree.toggleOrder(); epoch++; return InteractionResult.handled(); }
            }
            if (comparison == null && event instanceof TextInput text && !filterFocused && tree.catalog() != null) {
                if (text.text().equalsIgnoreCase("s")) { tree.toggleOrder(); epoch++; return InteractionResult.handled(); }
                if (text.text().equalsIgnoreCase("c") || text.text().equalsIgnoreCase("b")) {
                    compare(text.text().equalsIgnoreCase("b") ? Mode.MERGE_BASE : Mode.TIPS); return InteractionResult.handled();
                }
                if (text.text().equals(" ") && tree.selectedRow() != null && tree.selectedRow().commit() != null) { activate(tree.selectedIndex()); return InteractionResult.handled(); }
            }
            if (comparison == null && (event instanceof TextInput || event instanceof PasteEvent)) {
                String text = event instanceof TextInput value ? value.text() : ((PasteEvent)event).text();
                if (text.length() + filter.length() <= 4096 && (!(event instanceof PasteEvent paste) || !paste.truncated())) {
                    if (event instanceof PasteEvent) filter.paste(text); else filter.insert(text);
                    filterFocused = true; changed();
                }
                return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ESCAPE && escape()) return InteractionResult.handled();
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.TAB && comparison == null) { filterFocused = !filterFocused; epoch++; return InteractionResult.handled(); }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ENTER && filterFocused) { filterFocused = false; epoch++; return InteractionResult.handled(); }
            if (field != null && filterFocused) {
                String before = filter.text(); var result = field.handle(event, context);
                if (!before.equals(filter.text())) changed();
                if (result.consumed()) return new InteractionResult<>(true, result.focusRequest(), Optional.empty(), result.pointerCaptureRequest());
            }
            if (comparison == null && event instanceof KeyStroke key) {
                if (key.key() == KeyStroke.Key.ARROW_LEFT) { left(); return InteractionResult.handled(); }
                if (key.key() == KeyStroke.Key.ARROW_RIGHT) { right(); return InteractionResult.handled(); }
            }
            TuiInputEvent listEvent = event;
            if (event instanceof KeyStroke key && key.has(KeyStroke.Modifier.CTRL) && (key.key() == KeyStroke.Key.HOME || key.key() == KeyStroke.Key.END))
                listEvent = KeyStroke.of(key.key());
            var result = list.handle(listEvent, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) adopt(changed.state(), Integer.compare(changed.state().selectedIndex(), list.state().selectedIndex()));
                else if (action instanceof ListView.ItemPressed item) {
                    adopt(item.state(), -1); long now = System.nanoTime(); int selected = comparison == null ? tree.selectedIndex() : fileState.selectedIndex();
                    boolean disclosure = comparison == null && selected >= 0 && event instanceof PointerEvent pointer
                        && (capturedRows.get(selected).kind() == Kind.GROUP && pointer.column() < list.bounds().x() + 2
                            || capturedRows.get(selected).kind() == Kind.SOURCE && pointer.column() >= list.bounds().x() + 2 && pointer.column() < list.bounds().x() + 4);
                    if (disclosure || pressed == selected && now - pressedAt < 400_000_000L) { pressed = -1; activate(selected); }
                    else { pressed = selected; pressedAt = now; }
                } else if (action instanceof ListView.Activated item) activate(item.itemIndex());
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return list.pointerCaptureActive() || field != null && field.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = list.cancelPointerCapture(reason);
            if (capturedEpoch == epoch) result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) adopt(changed.state(), 0); });
            if (field != null) field.cancelPointerCapture(reason); return result;
        }
    }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
}
