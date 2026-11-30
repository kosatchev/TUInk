package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.workbench.history.FileVersion;
import dev.tuink.workbench.history.FileVersion.CompareMode;
import dev.tuink.workbench.history.CheckpointHistorySource;
import dev.tuink.project.git.RepositoryFileHistory.*;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.*;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Active-file history. Retained state and immutable placement snapshots; all Git I/O is external. */
final class FileHistoryPanel {
    private int maximumCommits = RepositoryHistory.MAX_COMMITS;
    void historyLimit(int value) { maximumCommits = value; }
    record Row(String text, EntryRequest entry, boolean metadata, GitHistoryGraph.Line ink,
               dev.tuink.editor.storage.DocumentCheckpoints.Entry local, FileVersion version) {
        Row(String text, EntryRequest entry, boolean metadata, GitHistoryGraph.Line ink) { this(text, entry, metadata, ink, null, null); }
        boolean selectable() { return !metadata && (entry != null || local != null || ink != null); }

    }
    private dev.tuink.project.git.RepositoryHistory.Filters filters=dev.tuink.project.git.RepositoryHistory.Filters.NONE;
    dev.tuink.project.git.RepositoryHistory.Filters filters(){return filters;}
    void filters(dev.tuink.project.git.RepositoryHistory.Filters value){if(filters.equals(value))return;filters=value;historyEpoch++;if(target!=null){target=target.withFilters(value);resetGitHistory("",true);}else {epoch++;rebuild();}}
    private Path file;
    private dev.tuink.editor.document.DocumentId localOwner;
    private List<dev.tuink.editor.storage.DocumentCheckpoints.Entry> localEntries = List.of();
    private boolean localLimited;
    private String localFailure = "";
    private String queryError = "";
    private FileVersion comparisonA;
    private java.util.function.BiConsumer<FileVersion, FileVersion> compare = (a, b) -> {};
    private Target target;
    private List<Page> pages = List.of();
    private List<Row> rows = List.of();
    private UiSymbols rowSymbols;
    private ListView.State state = ListView.State.initial();
    private String message = "Open a saved file to view its history";
    private boolean requested, reading, busy, refreshRequested;
    private long historyEpoch, epoch;
    private CompareMode mode = CompareMode.CURRENT;
    boolean modeFocused;
    private boolean viewFocused;
    private View view = View.CURRENT;
    private final DropDown<View> views = new DropDown<>(Arrays.stream(View.values())
        .map(value -> new DropDown.Option<>(value, value.label())).toList(), View.CURRENT);
    private final DropDown<CompareMode> comparisons = new DropDown<>(Arrays.stream(CompareMode.values())
        .map(value -> new DropDown.Option<>(value, value.label())).toList(), CompareMode.CURRENT);
    private final dev.tuiframe.input.ClickTracker<Integer> clicks = new dev.tuiframe.input.ClickTracker<>();
    private Consumer<FileVersion> open = ignored -> {};
    private java.util.function.Function<EntryRequest, FileVersion> gitVersions = entry -> new FileVersion(
        new FileVersion.Key(FileVersion.Origin.GIT, entry.target().context().location().gitDirectory(), entry.entry().commit().objectId()),
        "Commit @" + entry.entry().commit().objectId().substring(0, 7), null,
        token -> { throw new java.io.IOException("Git version provider is unavailable"); }, null, null);
    Placement placement;

    Path file() { return file; }
    Target target() { return target; }
    CompareMode mode() { return mode; }
    View view() { return view; }
    void view(View value) {
        if (value == view) return;
        var marked = comparisonA;
        view = value; views.setValue(value);
        if (target != null) target = target.withView(value);
        clear(); comparisonA = marked; message = ""; requested = target != null;
    }
    void dismissPopups() { views.dismissPopup(); comparisons.dismissPopup(); }
    void focusList() { modeFocused = viewFocused = false; dismissPopups(); }
    void focusControls() { viewFocused = target != null; modeFocused = !viewFocused; }
    boolean moveFocus(boolean reverse) {
        dismissPopups();
        if (viewFocused) { if (reverse) return false; viewFocused = false; modeFocused = true; }
        else if (modeFocused) {
            if (reverse && target == null) return false;
            modeFocused = false; viewFocused = reverse;
        }
        else { if (!reverse) return false; modeFocused = true; }
        return true;
    }
    List<Row> rows() { return rows; }
    long historyEpoch() { return historyEpoch; }
    boolean reading() { return reading; }
    int loaded() { return pages.stream().mapToInt(page -> page.entries().size()).sum(); }
    int selectedIndex() { return state.selectedIndex(); }
    void onOpen(Consumer<FileVersion> callback) { open = callback; }
    void gitVersions(java.util.function.Function<EntryRequest, FileVersion> provider) { gitVersions = provider; }
    void onCompare(java.util.function.BiConsumer<FileVersion, FileVersion> callback) { compare = callback; }
    FileVersion selectedVersion() {
        int at = state.selectedIndex(); return at < 0 || at >= rows.size() ? null : rows.get(at).version();
    }
    void locals(dev.tuink.editor.document.DocumentId owner,
        List<dev.tuink.editor.storage.DocumentCheckpoints.Entry> values, boolean limited, String failure) {
        if (java.util.Objects.equals(owner, localOwner) && localEntries == values && localLimited == limited && localFailure.equals(failure)) return;
        if (!java.util.Objects.equals(owner, localOwner)) comparisonA = null;
        if (comparisonA != null && comparisonA.key().origin() == FileVersion.Origin.LOCAL
            && values.stream().noneMatch(value -> value.label().equals(comparisonA.key().value()))) comparisonA = null;
        localOwner = owner; localEntries = values; localLimited = limited; localFailure = failure;
        historyEpoch++; epoch++; rebuild();
    }
    void context(Path value) {
        if (Objects.equals(file, value)) return;
        file = value; target = null; localOwner = null; localEntries = List.of(); comparisonA = null;
        message = value == null ? "Open a document to view its history" : UiSymbols.drawing("Reading repository…");
        clear();
    }
    private void clear() {
        dismissPopups(); pages = List.of(); rows = List.of(); state = ListView.State.initial();
        requested = reading = busy = false; clicks.cancel(); comparisonA = null; queryError = ""; historyEpoch++; epoch++; rebuild();
    }
    void target(Target value) {
        if (Objects.equals(target, value)) return;
        target = value; resetGitHistory("", true);
    }
    void unavailable(String text) {
        if (target == null && message.equals(text)) return;
        target = null; resetGitHistory(text, false);
    }
    /** Repository discovery must not revoke a comparison of retained document checkpoints. */
    private void resetGitHistory(String text, boolean request) {
        var selected = selectedVersion();
        boolean local = selected != null && selected.key().origin() == FileVersion.Origin.LOCAL
            && (comparisonA == null || comparisonA.key().origin() == FileVersion.Origin.LOCAL);
        message = text;
        if (!local) clear();
        else {
            dismissPopups(); pages = List.of(); reading = false; queryError = "";
            clicks.cancel(); epoch++; rebuild();
        }
        requested = request;
    }
    void refresh() { refreshRequested = true; }
    boolean takeRefresh() { boolean result = refreshRequested; refreshRequested = false; return result; }
    void reload() { clear(); message = ""; requested = target != null; }
    boolean requested() { return requested; }
    PageRequest takeRequest() {
        if (!requested || target == null) return null;
        requested = false; reading = true; epoch++;
        return new PageRequest(target, loaded(), Math.min(100, maximumCommits - loaded()),
            pages.isEmpty() ? "" : pages.getLast().traversalVersion());
    }
    void accept(Page page) {
        if (!page.request().target().equals(target) || page.request().offset() != loaded()) return;
        var next = new ArrayList<>(pages); next.add(page); pages = List.copyOf(next);
        reading = false; message = ""; epoch++; rebuild();
    }
    void failure(String text) { reading = busy = requested = false; queryError = text; epoch++; }
    void cancelled() { reading = busy = false; epoch++; }
    void busy() { busy = true; queryError = ""; epoch++; }
    void toggleMode() { mode = mode == CompareMode.CURRENT ? CompareMode.PREVIOUS : CompareMode.CURRENT; comparisons.setValue(mode); epoch++; }
    private boolean more() { return !pages.isEmpty() && pages.getLast().hasMore() && loaded() < maximumCommits; }
    private void activate(int index) {
        if (busy || index < 0 || index >= rows.size()) return;
        Row row = rows.get(index);
        if (row.version() != null) open.accept(row.version());
        else if (more() && !reading) { requested = true; epoch++; }
    }
    String status() {
        if (!queryError.isEmpty()) return queryError;
        if (!localFailure.isEmpty()) return localFailure;
        if (!message.isEmpty() && localEntries.isEmpty()) return message;
        if (busy) return UiSymbols.drawing("Reading file Diff…");
        int at = state.selectedIndex();
        if (at >= 0 && at < rows.size() && rows.get(at).local() != null) {
            var value = rows.get(at).local();
            return "[LOCAL] " + value.label() + UiSymbols.drawing(" · ") + value.kind() + UiSymbols.drawing(" · ") + value.createdAt()
                + UiSymbols.drawing(" · ") + mode.label() + UiSymbols.drawing(" · Previous: ") + (value.previousId() == 0 ? "unavailable" : "L" + value.previousId())
                + UiSymbols.drawing(" · Source: ") + (value.derivedFromId() == 0 ? "unknown" : "L" + value.derivedFromId()) + UiSymbols.drawing(" · A mark · B compare") + (comparisonA == null ? "" : UiSymbols.drawing(" · A: ") + comparisonA.label());
        }
        if (at >= 0 && at < rows.size() && rows.get(at).entry() != null) {
            var entry = rows.get(at).entry().entry();
            return entry.commit().objectId() + UiSymbols.drawing(" · ") + GitPath.display(entry.commit().subject()) + UiSymbols.drawing(" · ")
                + GitPath.display(entry.commit().author()) + UiSymbols.drawing(" · ") + entry.change().path().label() + (entry.branches().isEmpty() ? "" : UiSymbols.drawing(" · Branches: ") + GitPath.display(String.join(", ", entry.branches()))) + UiSymbols.drawing(" · ") + mode.label()
                + UiSymbols.drawing(" · A mark · B compare") + (comparisonA == null ? "" : UiSymbols.drawing(" · A: ") + comparisonA.label());
        }
        return reading ? UiSymbols.drawing("Reading file history…") : UiSymbols.drawing("History · ") + loaded() + UiSymbols.drawing(" commits · ") + mode.label();
    }
    private void rebuild() {
        rowSymbols = UiSymbols.current();
        FileVersion previous = selectedVersion();
        var entries = new ArrayList<EntryRequest>();
        for (var page : pages) for (var entry : page.entries()) entries.add(new EntryRequest(page, entry));
        var ids = new HashSet<String>(); for (var entry : entries) ids.add(entry.entry().commit().objectId());
        // Only draw real parent edges present in this file history. Dotted stems mark omitted commits.
        var graphCommits = entries.stream().map(value -> {
            var c = value.entry().commit();
            return new RepositoryHistory.Commit(c.objectId(), c.parents().stream().filter(ids::contains).toList(),
                c.author(), c.authoredAt(), c.subject(), c.shallowBoundary());
        }).toList();
        var graph = GitHistoryGraph.layout(graphCommits); var next = new ArrayList<Row>();
        if(filters.active())next.add(new Row(filters.summary(),null,true,null));
        if(pages.stream().anyMatch(Page::filterLimited))next.add(new Row(UiSymbols.drawing("Filtered scan limited · narrow the query"),null,true,null));
        var time = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault());
        for (int i = localEntries.size() - 1; i >= 0; i--) {
            var checkpoint = localEntries.get(i);
            String title = "[LOCAL] " + (checkpoint.kind() == dev.tuink.editor.storage.DocumentCheckpoints.Kind.SAVED ? "Saved" : "Opened");
            var version = CheckpointHistorySource.version(localOwner, checkpoint);
            next.add(new Row(title, null, false, new GitHistoryGraph.Line(-1, UiSymbols.drawing("◆ "), List.of(3, 3)), checkpoint, version));
            next.add(new Row(checkpoint.label() + UiSymbols.drawing(" · ") + time.format(checkpoint.createdAt())
                + (checkpoint.derivedFromId() > 0 && checkpoint.derivedFromId() != checkpoint.previousId() ? " ↰ L" + checkpoint.derivedFromId() : ""), null, true,
                new GitHistoryGraph.Line(-1, i > 0 ? UiSymbols.drawing("┊ ") : "  ", List.of(3, 3)), checkpoint, version));
        }
        if (localLimited) next.add(new Row("Older local versions released", null, true, null));
        if (!localEntries.isEmpty() && !entries.isEmpty()) next.add(new Row("Git commits", null, true, null));
        for (var line : graph.lines()) {
            if (line.connector()) { next.add(new Row("", null, true, GitHistoryGraph.leftGrowing(line, graph.width(), 2))); continue; }
            var entry = entries.get(line.commitIndex()); var c = entry.entry().commit();
            var version = gitVersions.apply(entry);
            next.add(new Row(GitPath.display(c.subject()), entry, false, GitHistoryGraph.leftGrowing(line, graph.width(), 2), null, version));
            if (!entry.entry().branches().isEmpty()) next.add(new Row("[" + GitPath.display(String.join(", ", entry.entry().branches())) + "]",
                entry, true, GitHistoryGraph.leftGrowing(GitHistoryGraph.metadata(line, graphCommits.get(line.commitIndex())), graph.width(), 2), null, version));
            var metadata = GitHistoryGraph.metadata(line, graphCommits.get(line.commitIndex()));
            if (!c.shallowBoundary() && c.parents().stream().anyMatch(parent -> !ids.contains(parent)))
                metadata = new GitHistoryGraph.Line(-1, line.text().replace('●', '⋮'), line.colors());
            next.add(new Row(GitPath.display(c.author()) + UiSymbols.drawing(" · ") + c.objectId().substring(0, 7), entry, true,
                GitHistoryGraph.leftGrowing(metadata, graph.width(), 2), null, version));
        }
        if (more()) next.add(new Row("[More commits]", null, false, GitHistoryGraph.leftGrowing(graph.continuation(), graph.width(), 2)));
        else if (!pages.isEmpty() && pages.getLast().hasMore()) next.add(new Row("History limited to " + maximumCommits + " commits", null, true, null));
        if (graph.limited()) next.add(new Row("Graph limited to 12 lanes", null, true, null));
        if (!pages.isEmpty() && view == View.LATEST_LOCAL) for (String name : pages.getFirst().absentBranches())
            next.add(new Row("[" + GitPath.display(name) + "] No file history", null, true, null));
        rows = List.copyOf(next);
        if (previous != null) for (int i = 0; i < rows.size(); i++) {
            FileVersion value = rows.get(i).version();
            if (!rows.get(i).metadata() && value != null && value.key().equals(previous.key())) {
                state = new ListView.State(i, Math.min(state.firstVisibleIndex(), i)); break;
            }
        }
    }
    private static String fit(String text, int width) {
        if (width <= 0) return "";
        return CellText.width(text) <= width ? text : width == 1 ? UiSymbols.cell('…') : CellText.clip(text, 0, width - 1) + UiSymbols.cell('…');
    }
    private static String label(Row row, int width) {
        String ink = row.ink() == null ? "" : row.ink().displayText();
        return ink + fit(row.text(), Math.max(0, width - ink.length()));
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) { return place(bounds, bounds, focused, enabled); }
    Placement place(Rect bounds, Rect viewport, boolean focused, boolean enabled) {
        if (rowSymbols != UiSymbols.current()) rebuild();
        boolean compact = bounds.height() < 4 || bounds.width() < 14;
        int controls = compact ? 0 : 3;
        views.setValue(view); comparisons.setValue(mode);
        if (compact) dismissPopups();
        var viewControl = compact ? null : views.layout(new Rect(bounds.x() + 6, bounds.y(), Math.max(0, bounds.width() - 6), 1), viewport);
        var compareControl = compact ? null : comparisons.layout(new Rect(bounds.x() + 8, bounds.y() + 1, Math.max(0, bounds.width() - 8), 1), viewport);
        Rect body = new Rect(bounds.x(), bounds.y() + controls, bounds.width(), Math.max(0, bounds.height() - controls));
        List<Row> captured = rows;
        var list = new ListView(compact ? 0 : captured.size(), index -> label(captured.get(index), Math.max(0, body.width() - 1)), state).layout(body);
        state = list.state();
        String notice = !localEntries.isEmpty() ? "" : !queryError.isEmpty() ? queryError : !message.isEmpty() ? message : reading && pages.isEmpty() ? UiSymbols.drawing("Reading file history…")
            : captured.isEmpty() ? !pages.isEmpty() && view != View.CURRENT ? "No local branches" : "No commits for this file" : "";
        placement = new Placement(bounds, viewControl, compareControl, list, captured, epoch, focused, enabled, compact,
            file == null ? localOwner == null ? "No active file" : "Untitled" : GitPath.display(file.getFileName().toString()), notice);
        return placement;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action>, PlacedPopup<ListView.Action> {
        private final Rect bounds;
        private final DropDown<View>.Placement viewControl;
        private final DropDown<CompareMode>.Placement compareControl;
        private final ListView.Placement list;
        private final List<Row> captured;
        private final long capturedEpoch;
        private final boolean focused, enabled, compact;
        private final String filename, notice;
        Placement(Rect bounds, DropDown<View>.Placement viewControl, DropDown<CompareMode>.Placement compareControl,
            ListView.Placement list, List<Row> captured, long epoch, boolean focused, boolean enabled, boolean compact, String filename, String notice) {
            this.bounds = bounds; this.viewControl = viewControl; this.compareControl = compareControl; this.list = list; this.captured = captured;
            capturedEpoch = epoch; this.focused = focused; this.enabled = enabled; this.compact = compact; this.filename = filename; this.notice = notice;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public boolean popupOpen() { return !compact && (viewControl.popupOpen() || compareControl.popupOpen()); }
        @Override public Rect popupBounds() { return compact ? bounds : viewControl.popupOpen() ? viewControl.popupBounds() : compareControl.popupBounds(); }
        @Override public void dismissPopup() { dismissPopups(); }
        @Override public void paintPopup(Canvas canvas, Theme theme, WidgetState widget) {
            if (!compact && focused && enabled) {
                viewControl.paintPopup(canvas, theme, new WidgetState(viewFocused && target != null, target != null));
                compareControl.paintPopup(canvas, theme, new WidgetState(modeFocused, true));
            }
        }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            if (capturedEpoch != epoch) return;
            var normal = theme.resolveStyle(WidgetThemeKeys.LIST_ITEM, theme.resolveStyle(WidgetThemeKeys.MODAL_BODY));
            if (compact) { CellText.drawClipped(canvas, bounds.x(), bounds.y(), fit(filename, bounds.width()), normal, bounds.width()); return; }
            CellText.drawClipped(canvas, bounds.x(), bounds.y(), "View:", normal, 6);
            viewControl.paint(canvas, theme, new WidgetState(focused && viewFocused && enabled && target != null, enabled && target != null));
            CellText.drawClipped(canvas, bounds.x(), bounds.y() + 1, "Compare:", normal, 8);
            compareControl.paint(canvas, theme, new WidgetState(focused && modeFocused && enabled, enabled));
            CellText.drawClipped(canvas, bounds.x(), bounds.y() + 2, fit(filename, bounds.width()), normal, bounds.width());
            list.paint(canvas, theme, new WidgetState(focused && !modeFocused && !viewFocused && enabled, enabled));
            Rect content = list.contentBounds();
            if (!notice.isEmpty() && content.height() > 0) {
                CellText.drawClipped(canvas, content.x(), content.y(), fit(notice, content.width()), normal, content.width()); return;
            }
            int selected = list.state().selectedIndex();
            FileVersion choice = selected >= 0 && selected < captured.size() ? captured.get(selected).version() : null;
            var selection = ControlStyles.listSelection(theme, new WidgetState(focused && !modeFocused && !viewFocused && enabled, enabled));
            for (int y = 0; y < content.height() && list.state().firstVisibleIndex() + y < captured.size(); y++) {
                int at = list.state().firstVisibleIndex() + y; Row row = captured.get(at);
                if (choice != null && row.version() != null && choice.key().equals(row.version().key())) {
                    canvas.fill(new Rect(content.x(), content.y() + y, content.width(), 1), selection);
                    CellText.drawClipped(canvas, content.x(), content.y() + y, label(row, content.width()), selection, content.width());
                } else if (row.ink() != null) for (int x = 0; x < row.ink().text().length() && x < content.width(); x++) {
                    char glyph = UiSymbols.current().character(row.ink().text().charAt(x)); if (glyph == ' ') continue;
                    var accent = theme.resolveStyle(GitGraphStyles.LANES.get(Math.floorMod(row.ink().colors().get(x), GitGraphStyles.LANES.size())));
                    canvas.put(content.x() + x, content.y() + y, String.valueOf(glyph),
                        new CellStyle(accent.fg() == CellColor.DEFAULT ? normal.fg() : accent.fg(), normal.bg(), accent.bold(), accent.underline(), normal.inverse()));
                }
            }
        }
        private InteractionResult<ListView.Action> control(TuiInputEvent event, FocusContext context, boolean history) {
            var result = history ? viewControl.handle(event, new FocusContext(focused && viewFocused && enabled && target != null, enabled && target != null, context.space()))
                : compareControl.handle(event, new FocusContext(focused && modeFocused, enabled, context.space()));
            if (result.output().orElse(null) == DropDown.Action.VALUE_CHANGED) {
                if (history) view(views.value());
                else { mode = comparisons.value(); epoch++; }
            }
            return result.mapOutput(ignored -> new ListView.StateChanged(state));
        }
        private void adopt(ListView.State next, int direction) {
            // Wheel and thumb scrolling may leave the selected commit offscreen.
            // Only skipping a nonselectable detail row needs visibility adjustment.
            if (next.selectedIndex() >= 0 && next.selectedIndex() < captured.size() && captured.get(next.selectedIndex()).selectable()) {
                state = next; return;
            }
            int at = next.selectedIndex(), step = direction > 0 ? 1 : -1, original = at;
            while (at >= 0 && at < captured.size() && !captured.get(at).selectable()) at += step;
            if (at < 0 || at >= captured.size()) {
                at = original; while (at >= 0 && at < captured.size() && !captured.get(at).selectable()) at -= step;
            }
            if (at < 0 || at >= captured.size()) { state = next; return; }
            int first = next.firstVisibleIndex(), height = list.contentBounds().height();
            if (height > 0) first = Math.max(0, at < first ? at : at >= first + height ? at - height + 1 : first);
            state = new ListView.State(at, first, next.drag());
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            clicks.beforeInput(event);
            if (capturedEpoch != epoch || compact || !enabled || !context.enabled()) return InteractionResult.handled();
            if (popupOpen()) return control(event, context, viewControl.popupOpen());
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS) {
                viewFocused = target != null && viewControl.bounds().contains(pointer.column(), pointer.row());
                modeFocused = compareControl.bounds().contains(pointer.column(), pointer.row());
            }
            if (viewFocused || modeFocused) {
                var result = control(event, context, viewFocused);
                if (result.consumed()) return result;
                if (!(event instanceof PointerEvent)) return InteractionResult.handled();
            }
            if (event instanceof TextInput text) {
                if (text.text().equalsIgnoreCase("a") && selectedVersion() != null) { comparisonA = selectedVersion(); epoch++; }
                else if (text.text().equalsIgnoreCase("b") && comparisonA != null && selectedVersion() != null) compare.accept(comparisonA, selectedVersion());
                else if (text.text().equalsIgnoreCase("m")) toggleMode();
                else if (text.text().equalsIgnoreCase("r")) refresh();
                return InteractionResult.handled();
            }
            TuiInputEvent forwarded = event;
            if (event instanceof KeyStroke key && key.has(KeyStroke.Modifier.CTRL) && (key.key() == KeyStroke.Key.HOME || key.key() == KeyStroke.Key.END)) forwarded = KeyStroke.of(key.key());
            var result = list.handle(forwarded, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) adopt(changed.state(), Integer.compare(changed.state().selectedIndex(), state.selectedIndex()));
                else if (action instanceof ListView.ItemPressed item) {
                    adopt(item.state(), -1); long now = System.nanoTime();
                    if (clicks.press(state.selectedIndex(), now)) activate(state.selectedIndex());
                } else if (action instanceof ListView.Activated item) activate(item.itemIndex());
            });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return list.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = list.cancelPointerCapture(reason);
            if (capturedEpoch == epoch) result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) adopt(changed.state(), 0); });
            return result;
        }
    }
}
