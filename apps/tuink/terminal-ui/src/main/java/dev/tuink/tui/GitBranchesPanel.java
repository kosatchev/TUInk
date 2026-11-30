package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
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
    private TreeView.State treeState = TreeView.State.initial();
    private TreeView<GitHistoryTree.Row> preparedTree;
    private List<GitHistoryTree.Row> preparedRows;
    private int preparedWidth = -1;
    private String unavailable = UiSymbols.label("Reading repository…"), error = "";
    private boolean catalogRequested, loading, busy;
    boolean filterFocused;
    private boolean orderFocused;
    private final DropDown<RepositoryHistory.Order> orders = new DropDown<>(List.of(
        new DropDown.Option<>(RepositoryHistory.Order.TOPOLOGICAL, "Topological"),
        new DropDown.Option<>(RepositoryHistory.Order.CHRONOLOGICAL, "Chronological")), RepositoryHistory.Order.TOPOLOGICAL);
    private long generation = Long.MIN_VALUE, epoch;
    private final dev.tuiframe.input.ClickTracker<Integer> clicks = new dev.tuiframe.input.ClickTracker<>();
    private Consumer<ComparisonRequest> choose = ignored -> {};
    private Consumer<FileRequest> open = ignored -> {};
    private Consumer<RepositoryHistory.CommitRequest> commit = ignored -> {};
    Placement placement;

    void historyLimit(int value) { tree.historyLimit(value); }
    void onCompare(Consumer<ComparisonRequest> callback) { choose = callback; }
    void onOpen(Consumer<FileRequest> callback) { open = callback; }
    void onCommit(Consumer<RepositoryHistory.CommitRequest> callback) { commit = callback; }
    long epoch() { return epoch; }
    boolean catalogRequested() { return catalogRequested; }
    boolean loading() { return loading; }
    boolean historyRequested() { return comparison == null && tree.requestReady(); }
    long historyEpoch() { return tree.historyEpoch(); }
    RepositoryHistory.PageRequest takeHistoryRequest() { return tree.takeRequest(); }
    void accept(RepositoryHistory.Page page) { tree.accept(page); epoch++; clicks.cancel(); }
    void historyFailure(String text) { tree.failure(text); epoch++; }
    void historyCancelled(long captured) { if (tree.historyEpoch() == captured) { tree.cancelled(); epoch++; } }
    void showHistory() { comparison = null; filterFocused = orderFocused = false; dismissPopup(); tree.showSelection(); epoch++; }
    void context(long value) {
        if (generation == value) return;
        generation = value; epoch++; tree.clear(); comparison = null; filter.set(""); filterFocused = orderFocused = false; dismissPopup();
        treeState = TreeView.State.initial(); preparedTree = null; preparedRows = null;
        fileState = ListView.State.initial(); unavailable = UiSymbols.label("Reading repository…"); error = "";
        loading = busy = false; clicks.cancel(); catalogRequested = true;
    }
    void requestCatalog() { epoch++; comparison = null; tree.refresh(); error = ""; busy = false; catalogRequested = true; clicks.cancel(); }
    void catalogStarted() { catalogRequested = false; loading = true; error = ""; }
    void unavailable(String text) { catalogRequested = loading = busy = false; unavailable = text; error = ""; }
    void accept(Catalog catalog) { tree.accept(catalog); loading = busy = false; error = unavailable = ""; epoch++; }
    void accept(Comparison value) {
        comparison = value; filterFocused = orderFocused = false; dismissPopup(); loading = busy = false; error = "";
        fileState = new ListView.State(value.changes().isEmpty() ? -1 : 0, 0); epoch++; clicks.cancel();
    }
    void failure(String text) { loading = busy = false; catalogRequested = false; error = text; epoch++; }
    void busy() { busy = true; error = ""; }
    void cancelled() { loading = busy = false; }
    void focusFilter() { if (comparison != null) escape(); filterFocused = true; orderFocused = false; dismissPopup(); filter.selectAll(); epoch++; }
    void dismissPopup() { orders.dismissPopup(); }
    void focusControls() { orderFocused = comparison == null; filterFocused = false; }
    boolean moveFocus(boolean reverse) {
        dismissPopup();
        if (comparison != null) return false;
        if (orderFocused) { if (reverse) return false; orderFocused = false; filterFocused = true; }
        else if (filterFocused) { filterFocused = false; orderFocused = reverse; }
        else if (reverse) filterFocused = true;
        else return false;
        epoch++; return true;
    }
    TextField focusedField() { return filterFocused && placement != null && placement.field != null ? filter : null; }
    boolean escape() {
        if (orders.popupOpen()) { dismissPopup(); return true; }
        if (orderFocused) { orderFocused = false; epoch++; return true; }
        if (filterFocused) { filterFocused = false; epoch++; return true; }
        if (comparison != null) { comparison = null; epoch++; return true; }
        if (tree.active() != null) { tree.collapse(); epoch++; return true; }
        return false;
    }
    void changed() { tree.filter(filter.text()); epoch++; clicks.cancel(); error = ""; }
    RepositoryHistory.Target historyTarget() { return tree.selectedTarget(); }
    FileRequest selectedFile() {
        int index = fileState.selectedIndex();
        return comparison == null || index < 0 || index >= comparison.changes().size()
            ? null : new FileRequest(comparison, comparison.changes().get(index));
    }
    String selectionStatus() {
        if (!error.isEmpty()) return error;
        if (!tree.error().isEmpty()) return tree.error();
        if (loading) return UiSymbols.label("Reading branches and tags…");
        if (busy) return UiSymbols.label("Reading comparison…");
        if (comparison != null) return comparison.request().label() + UiSymbols.label(" · base ") + shortId(comparison.baseObject()) + UiSymbols.label(" · Enter Diff · Esc tree");
        var row = tree.selectedRow(); if (row == null) return unavailable;
        if (row.commit() != null) {
            var value = row.commit().commit();
            return value.objectId() + UiSymbols.label(" · ") + GitPath.display(value.subject()) + UiSymbols.label(" · ") + GitPath.display(value.author())
                + UiSymbols.label(" · ") + GitPath.display(value.authoredAt()) + (row.suffix().isEmpty() ? "" : UiSymbols.label(" · ") + row.suffix()) + UiSymbols.label(" · Enter files · Left tree");
        }
        Ref ref = tree.selectedBranch();
        if (ref != null) {
            String upstream = switch (ref.tracking()) {
                case NONE -> "no upstream"; case GONE -> "upstream gone: " + GitPath.display(ref.upstream());
                case KNOWN -> GitPath.display(ref.upstream()) + (UiSymbols.current() == UiSymbols.ASCII ? " +" + ref.ahead() + "/-" + ref.behind() : " ↑" + ref.ahead() + " ↓" + ref.behind());
            };
            return GitPath.display(ref.name()) + UiSymbols.label(" · ") + shortId(ref.objectId()) + UiSymbols.label(" · ") + GitPath.display(ref.subject())
                + UiSymbols.label(" · ") + upstream + UiSymbols.label(" · Enter history · C compare · B merge base");
        }
        String label = row.kind() == Kind.SOURCE && row.source().all() ? tree.selectedTarget().label() : row.text();
        return label + (tree.reading() ? UiSymbols.label(" · Reading commits…") : "") + UiSymbols.label(" · Enter expand · S order");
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
        clicks.cancel();
    }
    private static String fitEnd(String text, int width) {
        return width <= 0 ? "" : CellText.width(text) <= width ? text : width == 1 ? UiSymbols.cell('…') : CellText.clip(text, 0, width - 1) + UiSymbols.cell('…');
    }
    static String rowText(GitHistoryTree.Row row, int width) {
        if (row.ink() == null) return fitEnd(row.text(), width);
        String prefix = row.ink().displayText(); int available = Math.max(0, width - prefix.length());
        String suffix = fitEnd(row.suffix(), Math.min(CellText.width(row.suffix()), Math.max(0, available / 2)));
        String text = suffix.isEmpty() ? fitEnd(row.text(), available)
            : CellText.fit(fitEnd(row.text(), Math.max(0, available - CellText.width(suffix) - 1)),
                Math.max(0, available - CellText.width(suffix) - 1)) + " " + suffix;
        return prefix + text;
    }
    private String fileRow(int index) {
        var change = comparison.changes().get(index);
        String path = change.beforePath() != null && change.afterPath() != null && !change.beforePath().equals(change.afterPath())
            ? change.beforePath().label() + UiSymbols.label(" → ") + change.afterPath().label() : change.path().label();
        return change.kind().name().charAt(0) + " " + path;
    }
    private TreeView<GitHistoryTree.Row> descriptors(List<GitHistoryTree.Row> rows, int width) {
        if (preparedTree != null && preparedRows == rows && preparedWidth == width) return preparedTree;
        var items = new ArrayList<TreeView.Item<GitHistoryTree.Row>>(rows.size());
        for (var row : rows) {
            boolean group = row.kind() == Kind.GROUP, source = row.kind() == Kind.SOURCE;
            int depth = group ? 0 : source || row.kind() == Kind.SEPARATOR ? 1 : 2;
            var kind = group ? tree.expanded(row.group()) ? TreeView.Kind.EXPANDED : TreeView.Kind.COLLAPSED
                : source ? row.source().equals(tree.active()) ? TreeView.Kind.EXPANDED : TreeView.Kind.COLLAPSED : TreeView.Kind.PLAIN;
            var selection = row.selectable() ? TreeView.Selection.SELECTABLE
                : row.kind() == Kind.METADATA ? TreeView.Selection.CONTINUATION : TreeView.Selection.INFORMATION;
            items.add(new TreeView.Item<>(row, rowText(row, group ? width - 2 : source ? width - 4 : width), depth, kind,
                "", LabelPolicy.DEFAULT, TreeView.Decoration.NONE,
                new TreeView.RowPolicy(selection, group || source || row.kind() == Kind.SEPARATOR ? -1 : 0)));
        }
        preparedRows = rows; preparedWidth = width;
        return preparedTree = new TreeView<>(items, TreeView.State.initial());
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) { return place(bounds, bounds, focused, enabled); }
    Placement place(Rect bounds, Rect viewport, boolean focused, boolean enabled) {
        boolean compact = bounds.width() < 14 || bounds.height() < 3;
        var headers = new ArrayList<String>();
        if (compact) headers.add("Git tree");
        else if (!error.isEmpty()) headers.add(error);
        else if (loading) headers.add(UiSymbols.label("Reading branches and tags…"));
        else if (tree.catalog() == null) headers.add(unavailable);
        if (!compact && comparison != null) {
            headers.add(comparison.request().mode().label()); headers.add("Base: " + shortId(comparison.baseObject()) + UiSymbols.label(" → ") + shortId(comparison.targetObject()));
            if (comparison.changes().isEmpty()) headers.add("No changed files");
        }
        boolean searching = !compact && comparison == null && (filterFocused || filter.length() > 0);
        int controls = compact ? 0 : comparison == null ? 1 + (searching ? 1 : 0) : 0;
        orders.setValue(tree.order());
        if (controls == 0) dismissPopup();
        var order = controls == 0 ? null : orders.layout(
            new Rect(bounds.x() + 7, bounds.y(), Math.max(0, bounds.width() - 7), 1), viewport);
        var field = searching ? filter.layout(new Rect(bounds.x() + 6, bounds.y() + 1, Math.max(0, bounds.width() - 6), 1)) : null;
        int countHeaders = Math.min(headers.size(), Math.max(0, bounds.height() - controls - 1));
        Rect body = new Rect(bounds.x(), bounds.y() + controls + countHeaders, bounds.width(), Math.max(0, bounds.height() - controls - countHeaders));
        var capturedRows = tree.rows();
        int count = compact ? 0 : comparison == null ? capturedRows.size() : comparison.changes().size();
        int contentWidth = Math.max(0, body.width() - 1);
        TreeView.Placement<GitHistoryTree.Row> nodes = null;
        ListView.Placement list = null;
        if (comparison == null) {
            nodes = descriptors(compact ? List.of() : capturedRows, contentWidth).layout(body,
                new TreeView.State(tree.selectedIndex(), tree.firstVisible(), treeState.horizontalOffset(), treeState.drag()));
            treeState = nodes.state(); tree.position(treeState.selectedIndex(), treeState.firstVisibleIndex());
        } else {
            list = new ListView(count, this::fileRow, fileState).layout(body); fileState = list.state();
        }
        placement = new Placement(bounds, list, nodes, field, order, List.copyOf(headers.subList(0, countHeaders)), controls, focused, enabled, compact, epoch, capturedRows, contentWidth);
        return placement;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action>, PlacedPopup<ListView.Action> {
        private final Rect bounds;
        private final ListView.Placement list;
        private final TreeView.Placement<GitHistoryTree.Row> nodes;
        final TextField.Placement field;
        private final DropDown<RepositoryHistory.Order>.Placement order;
        private final List<String> headers;
        private final int controls, rowWidth;
        private final boolean focused, enabled, compact;
        private final long capturedEpoch;
        private final List<GitHistoryTree.Row> capturedRows;
        Placement(Rect bounds, ListView.Placement list, TreeView.Placement<GitHistoryTree.Row> nodes, TextField.Placement field, DropDown<RepositoryHistory.Order>.Placement order,
            List<String> headers, int controls, boolean focused, boolean enabled, boolean compact, long capturedEpoch, List<GitHistoryTree.Row> rows, int rowWidth) {
            this.bounds = bounds; this.list = list; this.nodes = nodes; this.field = field; this.order = order; this.headers = headers;
            this.controls = controls; this.rowWidth = rowWidth; this.focused = focused; this.enabled = enabled; this.compact = compact; this.capturedEpoch = capturedEpoch; capturedRows = rows;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public boolean popupOpen() { return order != null && order.popupOpen(); }
        @Override public Rect popupBounds() { return order == null ? bounds : order.popupBounds(); }
        @Override public void dismissPopup() { GitBranchesPanel.this.dismissPopup(); }
        @Override public void paintPopup(Canvas canvas, Theme theme, WidgetState state) {
            if (order != null && capturedEpoch == epoch && focused && enabled)
                order.paintPopup(canvas, theme, new WidgetState(orderFocused, true));
        }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            if (capturedEpoch != epoch) return;
            var normal = theme.resolveStyle(WidgetThemeKeys.LIST_ITEM, theme.resolveStyle(WidgetThemeKeys.MODAL_BODY));
            if (order != null) {
                CellText.drawClipped(canvas, bounds.x(), bounds.y(), "Order:", normal, 7);
                order.paint(canvas, theme, new WidgetState(focused && orderFocused && enabled, enabled));
            }
            if (field != null) {
                CellText.drawClipped(canvas, bounds.x(), bounds.y() + 1, "Find:", normal, 6);
                field.paint(canvas, theme, new WidgetState(focused && filterFocused && enabled, enabled));
            }
            for (int i = 0; i < headers.size(); i++) CellText.drawClipped(canvas, bounds.x(), bounds.y() + controls + i, headers.get(i), normal, bounds.width());
            var selectedStyle = ControlStyles.listSelection(theme, new WidgetState(focused && !filterFocused && !orderFocused && enabled, enabled));
            var bodyState = new WidgetState(focused && !filterFocused && !orderFocused && enabled, enabled);
            if (nodes != null) nodes.paint(canvas, theme, bodyState); else list.paint(canvas, theme, bodyState);
            if (comparison != null || compact) return;
            int selected = nodes.state().selectedIndex();
            RepositoryHistory.CommitRequest chosen = selected >= 0 && selected < capturedRows.size() ? capturedRows.get(selected).commit() : null;
            Rect content = nodes.contentBounds();
            for (int y = 0; y < content.height() && nodes.state().firstVisibleIndex() + y < capturedRows.size(); y++) {
                int index = nodes.state().firstVisibleIndex() + y; var row = capturedRows.get(index);
                boolean selectedCommit = chosen != null && chosen.equals(row.commit());
                if (selectedCommit && index != selected) {
                    canvas.fill(new Rect(content.x(), content.y() + y, content.width(), 1), selectedStyle);
                    CellText.drawClipped(canvas, content.x(), content.y() + y, CellText.clip(rowText(row, rowWidth), nodes.state().horizontalOffset(), content.width()), selectedStyle, content.width());
                }
                if (row.ink() == null || selectedCommit || index == selected) continue;
                var ink = row.ink();
                int hidden = nodes.state().horizontalOffset();
                for (int x = hidden; x < ink.text().length() && x - hidden < content.width(); x++) if (ink.text().charAt(x) != ' ') {
                    var accent = theme.resolveStyle(GitGraphStyles.LANES.get(Math.floorMod(ink.colors().get(x), GitGraphStyles.LANES.size())));
                    var fg = accent.fg() == CellColor.DEFAULT ? normal.fg() : accent.fg();
                    canvas.put(content.x() + x - hidden, content.y() + y, UiSymbols.cell(ink.text().charAt(x)),
                        new CellStyle(fg, normal.bg(), accent.bold(), accent.underline(), normal.inverse()));
                }
            }
        }
        private void adopt(TreeView.State state) {
            treeState = state; tree.position(state.selectedIndex(), state.firstVisibleIndex());
        }
        private void pressed(int selected) {
            long now = System.nanoTime();
            if (clicks.press(selected, now)) activate(selected);
        }
        private InteractionResult<ListView.Action> treeResult(InteractionResult<TreeView.Action<GitHistoryTree.Row>> result) {
            if (capturedEpoch != epoch) {
                if (result.pointerCaptureRequest() == PointerCaptureRequest.RELEASE)
                    treeState = new TreeView.State(treeState.selectedIndex(), treeState.firstVisibleIndex(), treeState.horizontalOffset());
                return result.mapOutput(ignored -> new ListView.StateChanged(ListView.State.initial()));
            }
            result.output().ifPresent(action -> {
                if (action instanceof TreeView.StateChanged<GitHistoryTree.Row> changed) adopt(changed.state());
                else if (action instanceof TreeView.ItemPressed<GitHistoryTree.Row> item) { adopt(item.state()); pressed(item.itemIndex()); }
                else if (action instanceof TreeView.ExpansionRequested<GitHistoryTree.Row> item) { adopt(item.state()); activate(item.itemIndex()); }
                else if (action instanceof TreeView.Activated<GitHistoryTree.Row> item) activate(item.itemIndex());
            });
            return result.mapOutput(ignored -> new ListView.StateChanged(new ListView.State(treeState.selectedIndex(), treeState.firstVisibleIndex(), treeState.drag())));
        }
        private InteractionResult<ListView.Action> orderInput(TuiInputEvent event, FocusContext context) {
            var result = order.handle(event, new FocusContext(focused && orderFocused && enabled, enabled, context.space()));
            if (result.output().orElse(null) == DropDown.Action.VALUE_CHANGED && orders.value() != tree.order()) {
                tree.toggleOrder(); epoch++; clicks.cancel();
            }
            return result.mapOutput(ignored -> new ListView.StateChanged(new ListView.State(tree.selectedIndex(), tree.firstVisible())));
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            clicks.beforeInput(event);
            if (!enabled || compact || capturedEpoch != epoch) return InteractionResult.handled();
            if (popupOpen()) return orderInput(event, context);
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS) {
                if (order != null && order.bounds().contains(pointer.column(), pointer.row())) { orderFocused = true; filterFocused = false; }
                else if (field != null && field.bounds().contains(pointer.column(), pointer.row())) { filterFocused = true; orderFocused = false; }
                else if ((nodes == null ? list.bounds() : nodes.bounds()).contains(pointer.column(), pointer.row())) filterFocused = orderFocused = false;
            }
            if (order != null && orderFocused) {
                var result = orderInput(event, context);
                if (result.consumed()) return result;
                if (!(event instanceof PointerEvent || event instanceof TextInput || event instanceof PasteEvent)
                    && !(event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ESCAPE || key.key() == KeyStroke.Key.TAB)))
                    return InteractionResult.handled();
            }
            if (comparison == null && event instanceof TextInput text && !filterFocused && !orderFocused && tree.catalog() != null) {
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
                    filterFocused = true; orderFocused = false; changed();
                }
                return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ESCAPE && escape()) return InteractionResult.handled();
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.TAB && comparison == null) { moveFocus(key.has(KeyStroke.Modifier.SHIFT)); return InteractionResult.handled(); }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ENTER && filterFocused) { filterFocused = false; epoch++; return InteractionResult.handled(); }
            if (field != null && filterFocused) {
                String before = filter.text(); var result = field.handle(event, context);
                if (!before.equals(filter.text())) changed();
                if (result.consumed()) return new InteractionResult<>(true, result.focusRequest(), Optional.empty(), result.pointerCaptureRequest());
            }
            TuiInputEvent listEvent = event;
            if (event instanceof KeyStroke key && key.has(KeyStroke.Modifier.CTRL) && (key.key() == KeyStroke.Key.HOME || key.key() == KeyStroke.Key.END))
                listEvent = KeyStroke.of(key.key());
            if (nodes != null) return treeResult(nodes.handle(listEvent, context));
            var result = list.handle(listEvent, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) fileState = changed.state();
                else if (action instanceof ListView.ItemPressed item) { fileState = item.state(); pressed(item.itemIndex()); }
                else if (action instanceof ListView.Activated item) activate(item.itemIndex());
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() {
            return (nodes == null ? list.pointerCaptureActive() : nodes.pointerCaptureActive()) || field != null && field.pointerCaptureActive();
        }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            InteractionResult<ListView.Action> result;
            if (nodes != null) result = treeResult(nodes.cancelPointerCapture(reason));
            else {
                result = list.cancelPointerCapture(reason);
                if (capturedEpoch == epoch) result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) fileState = changed.state(); });
            }
            if (field != null) field.cancelPointerCapture(reason); return result;
        }
    }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
}
