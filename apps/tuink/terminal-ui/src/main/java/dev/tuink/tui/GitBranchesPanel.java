package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Cached branch browser and changed-file list. All repository work is requested through typed callbacks. */
final class GitBranchesPanel {
    enum Page { BRANCHES, FILES }
    final TextField filter = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    private Catalog catalog;
    private Comparison comparison;
    private String comparedBranch;
    private List<Ref> matches = List.of();
    private ListView.State state = ListView.State.initial();
    private Mode mode = Mode.TIPS;
    private Page page = Page.BRANCHES;
    private String error = "", unavailable = "Reading repository…";
    private boolean catalogRequested, loading, busy;
    boolean filterFocused;
    private long generation = Long.MIN_VALUE, epoch;
    private int pressed = -1;
    private long pressedAt;
    private Consumer<ComparisonRequest> choose = ignored -> {};
    private Consumer<FileRequest> open = ignored -> {};
    Placement placement;

    void onCompare(Consumer<ComparisonRequest> choose) { this.choose = choose; }
    void onOpen(Consumer<FileRequest> open) { this.open = open; }
    long epoch() { return epoch; }
    boolean catalogRequested() { return catalogRequested; }
    boolean loading() { return loading; }
    void context(long generation) {
        if (this.generation == generation) return;
        this.generation = generation; epoch++; catalog = null; comparison = null; comparedBranch = null; matches = List.of();
        filter.set(""); filterFocused = false; state = ListView.State.initial(); page = Page.BRANCHES;
        error = ""; unavailable = "Reading repository…"; loading = busy = false; pressed = -1;
        catalogRequested = true;
    }
    void requestCatalog() { epoch++; page = Page.BRANCHES; comparison = null; error = ""; busy = false; catalogRequested = true; }
    void catalogStarted() { catalogRequested = false; loading = true; error = ""; }
    void unavailable(String text) { catalogRequested = loading = busy = false; unavailable = text; error = ""; }
    void accept(Catalog catalog) { this.catalog = catalog; loading = busy = false; error = ""; unavailable = ""; rebuild(); }
    void accept(Comparison comparison) {
        comparedBranch = comparison.request().selected().fullName();
        this.comparison = comparison; page = Page.FILES; filterFocused = false; loading = busy = false;
        error = ""; epoch++; state = new ListView.State(comparison.changes().isEmpty() ? -1 : 0, 0); pressed = -1;
    }
    void failure(String text) { loading = busy = false; error = text; catalogRequested = false; }
    void busy() { busy = true; error = ""; }
    void cancelled() { busy = false; }
    void focusFilter() {
        if (page == Page.FILES) escape();
        filterFocused = true; filter.selectAll();
    }
    TextField focusedField() { return page == Page.BRANCHES && filterFocused && placement != null && placement.field != null ? filter : null; }
    boolean escape() {
        if (filterFocused) { filterFocused = false; return true; }
        if (page == Page.FILES) {
            page = Page.BRANCHES; comparison = null; epoch++; rebuild(comparedBranch); return true;
        }
        return false;
    }
    void changed() { epoch++; pressed = -1; error = ""; rebuild(); }
    void toggleMode() { mode = mode == Mode.TIPS ? Mode.MERGE_BASE : Mode.TIPS; epoch++; error = ""; }
    private void rebuild() {
        String selected = state.selectedIndex() >= 0 && state.selectedIndex() < matches.size() ? matches.get(state.selectedIndex()).fullName() : null;
        rebuild(selected);
    }
    private void rebuild(String selected) {
        String query = filter.text().toLowerCase(Locale.ROOT);
        matches = catalog == null ? List.of() : catalog.refs().stream().filter(ref -> ref.name().toLowerCase(Locale.ROOT).contains(query)).toList();
        int index = -1;
        for (int i = 0; i < matches.size(); i++) if (matches.get(i).fullName().equals(selected)) { index = i; break; }
        state = new ListView.State(index < 0 && !matches.isEmpty() ? 0 : index, 0);
    }
    String selectionStatus() {
        if (!error.isEmpty()) return error;
        if (page == Page.FILES && comparison != null) return comparison.request().label() + " · base " + shortId(comparison.baseObject()) + " · Enter Diff · Esc branches";
        var ref = selectedRef(); if (ref == null) return loading ? "Reading branches…" : unavailable;
        String upstream = switch (ref.tracking()) {
            case NONE -> "no upstream"; case GONE -> "upstream gone: " + GitPath.display(ref.upstream());
            case KNOWN -> GitPath.display(ref.upstream()) + " ↑" + ref.ahead() + " ↓" + ref.behind();
        };
        return GitPath.display(ref.name()) + " · " + shortId(ref.objectId()) + " · " + GitPath.display(ref.subject())
            + " · " + GitPath.display(ref.committedAt()) + " · " + upstream;
    }
    private Ref selectedRef() { return state.selectedIndex() < 0 || state.selectedIndex() >= matches.size() ? null : matches.get(state.selectedIndex()); }
    RepositoryHistory.Target historyTarget() {
        Ref selected = page == Page.FILES && comparison != null ? comparison.request().selected() : selectedRef();
        return catalog == null || selected == null ? null : new RepositoryHistory.Target(catalog.request(), selected);
    }
    private String row(int index) {
        if (page == Page.FILES) {
            Change change = comparison.changes().get(index);
            String path = change.beforePath() != null && change.afterPath() != null && !change.beforePath().equals(change.afterPath())
                ? change.beforePath().label() + " → " + change.afterPath().label() : change.path().label();
            return marker(change.kind()) + " " + path;
        }
        Ref ref = matches.get(index); boolean current = catalog.request().head().kind() == RepositorySnapshot.HeadKind.BRANCH
            && ref.fullName().equals("refs/heads/" + catalog.request().head().name());
        return (current ? "* " : "  ") + (ref.scope() == Scope.REMOTE ? "[r] " : "") + GitPath.display(ref.name())
            + " · " + shortId(ref.objectId()) + " · " + GitPath.display(ref.subject());
    }
    private void activate(int index, long capturedEpoch) {
        if (capturedEpoch != epoch || loading || busy) return;
        if (page == Page.FILES && comparison != null && index >= 0 && index < comparison.changes().size())
            open.accept(new FileRequest(comparison, comparison.changes().get(index)));
        else if (catalog != null && index >= 0 && index < matches.size()) choose.accept(new ComparisonRequest(catalog.request(), matches.get(index), mode));
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) {
        boolean compact = bounds.height() < 4 || bounds.width() < 14;
        var headers = new java.util.ArrayList<String>();
        if (!error.isEmpty()) headers.add(error);
        else if (loading) headers.add("Reading branches…");
        else if (busy) headers.add("Reading comparison…");
        else if (catalog == null) headers.add(unavailable);
        if (page == Page.FILES && comparison != null) {
            headers.add(comparison.request().mode().label());
            headers.add("Base: " + shortId(comparison.baseObject()) + " → " + shortId(comparison.targetObject()));
            if (comparison.truncated()) headers.add("File list limited");
            if (comparison.changes().isEmpty()) headers.add("No changed files");
        } else if (catalog != null) {
            headers.add("Current: " + catalog.request().head().label());
            headers.add("Last fetch: unknown");
            if (catalog.truncated()) headers.add("Branch list limited");
            if (catalog.omittedNonCommitRefs() > 0) headers.add("Non-commit refs omitted: " + catalog.omittedNonCommitRefs());
            if (matches.isEmpty()) headers.add(catalog.refs().isEmpty() ? "No branches yet" : "No matching branches");
        }
        if (compact) headers = new java.util.ArrayList<>(List.of("Enlarge Git palette for branches"));
        int controls = !compact && page == Page.BRANCHES ? 2 : 0;
        TextField.Placement field = controls == 0 ? null : filter.layout(new Rect(bounds.x() + 7, bounds.y(), Math.max(0, bounds.width() - 7), 1));
        var tips = controls == 0 ? null : new Button(mode == Mode.TIPS ? "*Tips" : "Tips").layout(new Rect(bounds.x(), bounds.y() + 1, 7, 1));
        int baseWidth = Math.min(Math.max(0, bounds.width() - 8), bounds.width() < 24 ? 7 : 14);
        var base = controls == 0 ? null : new Button((mode == Mode.MERGE_BASE ? "*" : "") + (bounds.width() < 24 ? "Base" : "Merge base"))
            .layout(new Rect(bounds.x() + 8, bounds.y() + 1, baseWidth, 1));
        int headerCount = Math.min(headers.size(), Math.max(0, bounds.height() - controls - (compact ? 0 : 1)));
        Rect body = new Rect(bounds.x(), bounds.y() + controls + headerCount, bounds.width(), Math.max(0, bounds.height() - controls - headerCount));
        int count = compact ? 0 : page == Page.FILES && comparison != null ? comparison.changes().size() : matches.size();
        var list = new ListView(count, this::row, state).layout(body); state = list.state();
        placement = new Placement(bounds, list, field, tips, base, List.copyOf(headers.subList(0, headerCount)), controls, focused, enabled, epoch);
        return placement;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        private final ListView.Placement list;
        final TextField.Placement field;
        private final PlacedInteractiveWidget<Button.Action> tips, base;
        private final List<String> headers;
        private final int controls;
        private final boolean focused, enabled;
        private final long capturedEpoch;
        Placement(Rect bounds, ListView.Placement list, TextField.Placement field, PlacedInteractiveWidget<Button.Action> tips,
            PlacedInteractiveWidget<Button.Action> base, List<String> headers, int controls, boolean focused, boolean enabled, long capturedEpoch) {
            this.bounds = bounds; this.list = list; this.field = field; this.tips = tips; this.base = base;
            this.headers = headers; this.controls = controls; this.focused = focused; this.enabled = enabled; this.capturedEpoch = capturedEpoch;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {
            var style = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            if (field != null) {
                CellText.drawClipped(canvas, bounds.x(), bounds.y(), "Filter:", style, 7);
                field.paint(canvas, theme, new WidgetState(focused && filterFocused, enabled));
                tips.paint(canvas, theme, new WidgetState(false, enabled)); base.paint(canvas, theme, new WidgetState(false, enabled));
            }
            for (int i = 0; i < headers.size(); i++) CellText.drawClipped(canvas, bounds.x(), bounds.y() + controls + i, headers.get(i), style, bounds.width());
            list.paint(canvas, theme, new WidgetState(focused && !filterFocused, enabled));
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (!enabled || capturedEpoch != epoch) return InteractionResult.handled();
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS) {
                if (field != null && field.bounds().contains(pointer.column(), pointer.row())) filterFocused = true;
                else if (list.bounds().contains(pointer.column(), pointer.row())) filterFocused = false;
            }
            if (tips != null && event instanceof PointerEvent) {
                var result = tips.handle(event, context);
                if (result.output().isPresent()) { if (mode != Mode.TIPS) toggleMode(); return InteractionResult.handled(); }
                result = base.handle(event, context);
                if (result.output().isPresent()) { if (mode != Mode.MERGE_BASE) toggleMode(); return InteractionResult.handled(); }
            }
            if (field != null && page == Page.BRANCHES && (event instanceof TextInput || event instanceof PasteEvent)) {
                String value = event instanceof TextInput text ? text.text() : ((PasteEvent) event).text();
                if (value.length() + filter.length() <= 4096 && (!(event instanceof PasteEvent paste) || !paste.truncated())) {
                    if (event instanceof PasteEvent) filter.paste(value); else filter.insert(value);
                    changed();
                }
                return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.TAB) {
                if (field != null) filterFocused = !filterFocused; return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ENTER && filterFocused) { filterFocused = false; return InteractionResult.handled(); }
            if (field != null && filterFocused) {
                String before = filter.text(); var result = field.handle(event, context);
                if (!before.equals(filter.text())) changed();
                if (result.consumed()) return new InteractionResult<>(true, result.focusRequest(), java.util.Optional.empty(), result.pointerCaptureRequest());
            }
            if (page == Page.BRANCHES && event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ARROW_LEFT || key.key() == KeyStroke.Key.ARROW_RIGHT)) {
                toggleMode(); return InteractionResult.handled();
            }
            var result = list.handle(event, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) state = changed.state();
                else if (action instanceof ListView.ItemPressed item) {
                    state = item.state(); long now = System.nanoTime();
                    if (pressed == item.itemIndex() && now - pressedAt < 400_000_000L) { pressed = -1; activate(item.itemIndex(), capturedEpoch); }
                    else { pressed = item.itemIndex(); pressedAt = now; }
                } else if (action instanceof ListView.Activated item) activate(item.itemIndex(), capturedEpoch);
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return list.pointerCaptureActive() || field != null && field.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = list.cancelPointerCapture(reason);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            if (field != null) field.cancelPointerCapture(reason); return result;
        }
    }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
    private static char marker(ChangeKind kind) { return switch (kind) { case ADDED -> 'A'; case MODIFIED -> 'M'; case DELETED -> 'D'; case RENAMED -> 'R'; case COPIED -> 'C'; case TYPE_CHANGED -> 'T'; }; }
}
