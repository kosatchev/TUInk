package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.search.SearchOptions;
import dev.tuiframe.surface.TextSurfaceGeometry;
import dev.tuiframe.surface.TextSurfaceInteraction;
import dev.tuiframe.surface.TextSurfacePointer;
import dev.tuiframe.surface.ReadOnlyTextSurface.Position;
import dev.tuink.tui.flow.SearchFocus;
import dev.tuink.tui.ui.SearchBarView;
import dev.tuink.tui.ui.SearchControls;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.memory.RenderMemoryBudget;
import dev.tuiframe.scroll.ScrollInteraction;
import dev.tuiframe.scroll.ScrollLayout;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.*;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** Read-only projections borrow shared geometry, navigation, gestures, raster and Find. */
abstract class GitTextTab implements WindowTab, AutoCloseable {
    private final PresentationId id = new PresentationId(UUID.randomUUID().toString());
    private final PresentationGroupId group = new PresentationGroupId(UUID.randomUUID().toString());
    private final TabUiState ui = new TabUiState();
    final long repositoryGeneration;
    java.nio.file.Path repositoryDirectory;
    boolean contextCurrent = true;
    boolean repositoryInvalidated;
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    final FocusManager<SearchFocus> searchFocus = new FocusManager<>();
    private final DropDown<SearchOptions.MatchMode> searchMode = SearchControls.modes(SearchOptions.MatchMode.SUBSTRING);
    private final GitTextHighlights highlights = new GitTextHighlights();
    private dev.tuink.tui.flow.TextViewPreferences.Options textOptions = dev.tuink.tui.flow.TextViewPreferences.defaults(dev.tuink.tui.flow.TextViewPreferences.View.DIFF);
    final GitTextSearch searchState = new GitTextSearch(this);
    private SearchOptions searchOptions = SearchController.toSearchOptions(SearchController.SearchUiOptions.DEFAULT);
    private Consumer<SearchOptions> optionsChanged = ignored -> {};
    RenderMemoryBudget renderBudget = RenderMemoryBudget.bounded(16L << 20);
    private final TextSurfacePointer<Position> pointer = new TextSurfacePointer<>(Object::equals);
    private final Consumer<String> copy;
    private ListView.State state = ListView.State.initial();
    private int left, contentWidth, tabWidth = 4;
    private boolean allSelected;
    private String copyFailure = "";
    private GitTextSelection textSelection;
    boolean queryFocused;
    Placement placement;
    private dev.tuink.tui.flow.DiffLayout diffMode = dev.tuink.tui.flow.DiffLayout.UNIFIED;
    private long contentEpoch;
    private final dev.tuiframe.input.ClickTracker<Integer> clicks = new dev.tuiframe.input.ClickTracker<>();
    private boolean closed;

    GitTextTab(long repositoryGeneration, Consumer<String> copy) {
        this.repositoryGeneration = repositoryGeneration; this.copy = copy;
    }
    abstract int rowCount();
    abstract String rowLabel(int index);
    abstract String status();
    boolean selectableRow(int index) { return true; }
    boolean initialTextCaret() { return false; }
    WidgetStyleRole rowStyle(int index) { return null; }
    boolean singleClickActivates(int index, PointerEvent event, Rect content) { return false; }
    GitDiffFiles diffFiles() { return null; }
    void prepareWidth(int width) {}
    record DecorationCell(int column, String glyph, WidgetStyleRole role) {}
    record StyleSpan(int column, int width, WidgetStyleRole role) {}
    List<DecorationCell> rowDecorations(int index) { return List.of(); }
    String copyRow(int index) { return rowLabel(index); }
    String searchRow(int index) {
        var files = diffFiles();
        return files != null && files.row(index).kind() == GitDiffFiles.Kind.FILE ? files.input(index).label() : copyRow(index);
    }
    boolean listSearchRow(int index) { return diffFiles() != null && diffFiles().row(index).kind() == GitDiffFiles.Kind.FILE; }
    String copyAll() { return String.join("\n", java.util.stream.IntStream.range(0, rowCount()).mapToObj(this::copyRow).toList()); }
    boolean canActivate() { return false; }
    boolean doubleClickActivates() { return false; }
    void activate(int index) {}
    boolean escape() { return false; }
    void nextHunk(boolean reverse) {}
    boolean extraInput(TuiInputEvent event) { return false; }
    PresentationCommands.RevealSource sourcePort() { return null; }
    record Tool(String label, Runnable action) {}
    List<Tool> tools() { return List.of(); }
    long epoch() { return contentEpoch; }
    int selectedIndex() { return state.selectedIndex(); }
    int horizontalOffset() { return left; }
    String positionStatus() {
        return (selectedIndex() + 1) + "/" + rowCount() + (allSelected ? UiSymbols.label(" · all rows selected") : "")
            + (copyFailure.isEmpty() ? "" : UiSymbols.label(" · ") + copyFailure)
            + (searchOpen() && !searchState.status().isEmpty() ? UiSymbols.label(" · ") + searchState.status() : "");
    }
    void configure(int tabs, SearchOptions options, RenderMemoryBudget budget, Consumer<SearchOptions> changed) {
        tabWidth = Math.max(1, tabs); renderBudget = budget; optionsChanged = changed; searchOptions(options);
    }
    dev.tuink.tui.flow.TextViewPreferences.Options textOptions() { return textOptions; }
    void textOptions(dev.tuink.tui.flow.TextViewPreferences.Options options) {
        if (textOptions.equals(options)) return;
        boolean geometryChanged = textOptions.lineNumbers() != options.lineNumbers();
        textOptions = options;
        if (geometryChanged) {
            pointer.cancel(); contentEpoch++; clicks.cancel();
            if (diffFiles() != null) diffFiles().lineNumbers(options.lineNumbers());
        }
    }

    void searchOptions(SearchOptions options) {
        if (!searchOptions.equals(options)) { searchOptions = options; searchState.invalidate(); }
    }
    SearchOptions searchOptions() { return searchOptions; }
    dev.tuink.tui.flow.DiffLayout diffMode() { return diffMode; }
    void diffLayout(dev.tuink.tui.flow.DiffLayout value) {
        diffMode = value; if (diffFiles() != null) diffFiles().mode(value);
    }
    GitTextContent textContent(int row, boolean before) {
        if (closed) return null;
        var files = diffFiles();
        var content = files == null ? null : files.textContent(row, before, renderBudget);
        if (content != null) content.surface.tabWidth(tabWidth);
        return content;
    }
    int textLine(GitTextContent content, int row) {
        var files = diffFiles(); if (files == null || !content.open()) return -1;
        var value = files.row(row); if (value == null || value.file() != content.file) return -1;
        int source = files.textSource(row, content.before);
        return source < 0 ? -1 : content.fromSource[source];
    }
    int textRow(GitTextContent content, int line) {
        return diffFiles().sourceIndex(content.file, content.sources[line]);
    }
    boolean valid(GitTextContent content) {
        return !closed && content.open() && diffFiles() != null && diffFiles().fileDiff(content.file) == content.diff
            && diffFiles().expanded(content.file) && diffFiles().parallel() == content.parallel;
    }
    boolean sameFile(GitTextContent content, int row) {
        var value = diffFiles() == null ? null : diffFiles().row(row);
        return value != null && value.file() == content.file;
    }
    /** Shared pane/gutter placement for paint, hit testing, selection and reveal. */
    Rect textPane(GitTextContent content) {
        return diffFiles().textPane(content.file, content.before);
    }
    boolean closed() { return closed; }
    int tabWidth() { return tabWidth; }
    int contentWidth() { return contentWidth; }
    void resetRows(int selected) {
        contentEpoch++; clicks.cancel(); allSelected = false; textSelection = null; pointer.cancel();
        searchState.invalidate(); left = 0; state = new ListView.State(selected, 0);
    }
    void adoptDiffRows(GitDiffFiles view, List<GitDiffFiles.Row> previous) {
        if (diffFiles() != view) return;
        var selected = state.selectedIndex() >= 0 && state.selectedIndex() < previous.size() ? previous.get(state.selectedIndex()) : null;
        var first = state.firstVisibleIndex() >= 0 && state.firstVisibleIndex() < previous.size() ? previous.get(state.firstVisibleIndex()) : null;
        int selection = selected == null ? view.firstFile() : view.index(selected.key(), selected.file());
        int top = first == null ? state.firstVisibleIndex() : view.index(first.key(), first.file());
        contentEpoch++; clicks.cancel(); allSelected = false; pointer.cancel(); searchState.invalidate();
        state = new ListView.State(selection, Math.max(0, top));
        if (textSelection != null && !textSelection.valid()) textSelection = null;
    }
    boolean diffInput(TuiInputEvent event) {
        var files = diffFiles(); if (files == null) return false;
        var selected = files.row(selectedIndex());
        if (event instanceof KeyStroke key && selected != null && selected.kind() == GitDiffFiles.Kind.FILE) {
            if (key.key() == KeyStroke.Key.ARROW_RIGHT) { files.expand(selectedIndex(), contextCurrent); return true; }
            if (key.key() == KeyStroke.Key.ARROW_LEFT) { files.collapse(selectedIndex()); return true; }
        }
        if (event instanceof TextInput text && text.text().equalsIgnoreCase("r")) { files.retry(selectedIndex(), contextCurrent); return true; }
        return false;
    }
    void diffHunk(boolean reverse) {
        var view = diffFiles(); if (view == null) return;
        int first = -1, last = -1, chosen = -1;
        for (int i = 0; i < view.size(); i++) {
            var row = view.content(i); if (row == null || row.marker() != '@') continue;
            int target = i + 1 < view.size() ? i + 1 : i;
            if (first < 0) first = target; last = target;
            if (reverse && target < selectedIndex()) chosen = target;
            if (!reverse && chosen < 0 && target > selectedIndex()) chosen = target;
        }
        if (first >= 0) { clearTextSelection(); select(chosen < 0 ? reverse ? last : first : chosen); }
    }
    @Override public PresentationId presentationId() { return id; }
    @Override public PresentationGroupId groupId() { return group; }
    @Override public TabUiState uiState() { return ui; }
    boolean searchOpen() { return ui.projectionSearch; }
    boolean queryFieldFocused() { return searchOpen() && queryFocused && searchFocus.focused().orElse(SearchFocus.FIND) == SearchFocus.FIND; }
    @Override public PresentationCommands commands() {
        return new PresentationCommands(action -> {
            if (action == PresentationCommands.CopyAction.SELECT_ALL) {
                var content = selectedContent(); textSelection = content == null ? null : new GitTextSelection(this, content);
                if (textSelection != null) { textSelection.all(); allSelected = false; }
                else if (diffFiles() == null) allSelected = true;
            } else if (textSelection != null && textSelection.valid() || textContent(selectedIndex(), beforeSelected()) != null || diffFiles() == null) {
                try { copyFailure = ""; copy.accept(copiedText()); }
                catch (dev.tuink.core.ClipboardLimitException refused) { copyFailure = refused.getMessage(); }
            }
        }, action -> {
            switch (action) {
                case OPEN -> {
                    pointer.cancel(); ui.projectionSearch = true; queryFocused = true; query.selectAll();
                    if (placement != null && placement.search != null) searchFocus.focus(placement.search.focusScope(), SearchFocus.FIND);
                }
                case CLOSE -> { ui.projectionSearch = false; queryFocused = false; searchMode.dismissPopup(); query.cancelMouseSelection(); }
                case NEXT -> find(false);
                case PREVIOUS -> find(true);
            }
        }, null, null, sourcePort(), canActivate() ? () -> activate(selectedIndex()) : null, null);
    }
    private boolean beforeSelected() { return diffFiles() != null && diffFiles().beforeSelected(); }
    record TextMark(String row, int file, boolean parallel, boolean before, Object anchor, Object caret) {}
    TextMark textMark() {
        var files=diffFiles();var row=files==null?null:files.row(selectedIndex());
        return new TextMark(row==null?Integer.toString(selectedIndex()):row.key(),row==null?-1:row.file(),files!=null&&files.parallel(),beforeSelected(),
            textSelection==null?null:textSelection.anchor,textSelection==null?null:textSelection.caret);
    }
    /** Original comparison row coordinates, independent of gutter width and Unified/Parallel layout. */
    List<Integer> patchRows(dev.tuink.project.git.RepositoryComparison.Snapshot snapshot, boolean selected) {
        var files = diffFiles();
        if (files == null || snapshot.detailLimited() || !contextCurrent) return List.of();
        var content = textContent(selectedIndex(), beforeSelected());
        if (content == null || content.diff == null) return List.of();
        var result = new java.util.ArrayList<Integer>();
        if (selected) {
            if (textSelection == null || !textSelection.valid() || !textSelection.range() || textSelection.content != content) return List.of();
            var start = textSelection.start(); var end = textSelection.end();
            int last = end.line() - (end.offset() == 0 ? 1 : 0);
            for (int i = start.line(); i <= last; i++) result.add(content.sources[i]);
            if (!content.parallel) {
                boolean plus = result.stream().anyMatch(i -> snapshot.rows().get(i).marker() == '+');
                boolean minus = result.stream().anyMatch(i -> snapshot.rows().get(i).marker() == '-');
                if (plus && minus) return List.of();
            }
        } else {
            int source = content.sources[textLine(content, selectedIndex())], first = -1, last = snapshot.rows().size();
            for (int i = source; i >= 0; i--) if (snapshot.rows().get(i).marker() == '@') { first = i + 1; break; }
            if (first < 0) return List.of();
            for (int i = source + 1; i < snapshot.rows().size(); i++) if (snapshot.rows().get(i).marker() == '@') { last = i; break; }
            for (int i = first; i < last; i++) if (snapshot.rows().get(i).marker() == '+' || snapshot.rows().get(i).marker() == '-') result.add(i);
        }
        if (result.stream().noneMatch(i -> snapshot.rows().get(i).marker() == '+' || snapshot.rows().get(i).marker() == '-')) return List.of();
        return List.copyOf(result);
    }
    private GitTextContent selectedContent() {
        var content = textContent(selectedIndex(), beforeSelected());
        if (content != null) return content;
        if (diffFiles() != null) {
            var row = diffFiles().row(selectedIndex());
            if (row != null && row.kind() == GitDiffFiles.Kind.FILE && diffFiles().expanded(row.file()))
                for (int index = selectedIndex() + 1; index < rowCount() && diffFiles().row(index).file() == row.file(); index++) {
                    content = textContent(index, beforeSelected()); if (content != null) return content;
                }
        }
        return null;
    }
    String copiedText() {
        if (textSelection != null && textSelection.valid()) return textSelection.copied();
        var content = textContent(selectedIndex(), beforeSelected());
        if (content != null) return content.text(textLine(content, selectedIndex()));
        if (diffFiles() != null) return "";
        return allSelected ? copyAll() : rowCount() == 0 ? "" : copyRow(Math.clamp(selectedIndex(), 0, rowCount() - 1));
    }
    boolean clearTextSelection() {
        if (textSelection == null) return false;
        textSelection = null; pointer.cancel(); searchState.clearActive(); return true;
    }
    void find(boolean reverse) {
        searchState.update(searchOptions);
        var hit = searchState.next(reverse, selectedIndex(), textSelection);
        if (hit == null) return;
        if (hit.content() == null) {
            pointer.cancel(); textSelection = null; allSelected = false;
            state = new ListView.State(hit.row(), Math.max(0, hit.row() - 2)); return;
        }
        pointer.cancel(); allSelected = false; textSelection = new GitTextSelection(this, hit.content());
        textSelection.match(hit.line(), hit.start(), hit.end());
        if (diffFiles() != null) diffFiles().selectBefore(hit.content().before);
        followTextCaret();
    }
    void applySearchAction(SearchBarView.Action action) {
        if (action == null) return;
        switch (action) {
            case FIND_NEXT -> find(false);
            case FIND_PREVIOUS -> find(true);
            case CLOSE_REQUESTED -> commands().search().execute(PresentationCommands.SearchAction.CLOSE);
            case TOGGLE_CASE -> { searchOptions(new SearchOptions(!searchOptions.caseInsensitive(), searchOptions.matchMode(), searchOptions.wholeWord())); optionsChanged.accept(searchOptions); }
            case TOGGLE_WORD -> { searchOptions(new SearchOptions(searchOptions.caseInsensitive(), searchOptions.matchMode(), !searchOptions.wholeWord())); optionsChanged.accept(searchOptions); }
            case MODE_CHANGED -> { searchOptions(new SearchOptions(searchOptions.caseInsensitive(), placement.search.modeValue(), searchOptions.wholeWord())); optionsChanged.accept(searchOptions); }
            default -> { }
        }
        searchState.update(searchOptions);
    }
    void select(int row) { allSelected = false; state = new ListView.State(row, Math.max(0, row - 2)); searchState.clearActive(); }
    void scroll(TuiInputEvent event) { if (placement != null) placement.handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds()))); }
    private String displayRow(int index, int offset, int width) {
        if (textContent(index, false) != null || textContent(index, true) != null)
            return diffFiles() == null ? CellText.clip(rowLabel(index), 0, Math.min(7, width)) : diffFiles().gutter(index);
        return diffFiles() == null ? CellText.clip(rowLabel(index), offset, width) : diffFiles().displayChrome(index, offset, width);
    }
    Placement prepare(Rect bounds, boolean focused) {
        var toolButtons = new java.util.ArrayList<ToolButton>();
        int toolbar = !tools().isEmpty() && bounds.height() > 2 ? 1 : 0, x = bounds.x();
        if (toolbar > 0) for (var tool : tools()) {
            int width = tool.label().length() + 2; if (x + width > bounds.rightExclusive()) break;
            toolButtons.add(new ToolButton(new Button(tool.label()).layout(new Rect(x, bounds.y(), width, 1)), tool.action())); x += width + 1;
        }
        Rect textBounds = new Rect(bounds.x(), bounds.y() + toolbar, bounds.width(), Math.max(0, bounds.height() - toolbar));
        var bar = searchOpen() ? SearchBarView.buildReadOnly(query, bounds.width(), !searchOptions.caseInsensitive(), searchOptions.matchMode(), searchOptions.wholeWord(), searchMode) : null;
        int searchRows = bar == null ? 0 : Math.min(Math.max(0, textBounds.height() - 1), bar.text().split("\n", -1).length);
        Rect searchBounds = new Rect(textBounds.x(), textBounds.y(), textBounds.width(), searchRows);
        Rect body = new Rect(textBounds.x(), textBounds.y() + searchRows, textBounds.width(), textBounds.height() - searchRows);
        prepareWidth(Math.max(0, body.width() - 1)); contentWidth = Math.max(0, body.width() - 1);
        if (textSelection != null && !textSelection.valid()) { textSelection = null; pointer.cancel(); }
        if (initialTextCaret() && textSelection == null && !allSelected) {
            var content = textContent(selectedIndex(), true);
            if (content != null) {
                textSelection = new GitTextSelection(this, content);
                textSelection.select(new Position(textLine(content, selectedIndex()), 0), false);
            }
        }
        if (searchOpen()) searchState.update(searchOptions);
        IntFunction<String> rowText = row -> displayRow(row, left, contentWidth);
        var list = (diffFiles() == null ? new ListView(rowCount(), rowText, state)
            : ListView.selectableText(rowCount(), rowText, state)).layout(body);
        state = list.state();
        var search = bar == null ? null : bar.place(id, searchBounds, searchBounds, bounds);
        if (search != null && queryFocused) search.activate(searchFocus);
        placement = new Placement(bounds, list, search, focused, List.copyOf(toolButtons), contentEpoch, left);
        return placement;
    }
    private record ToolButton(PlacedInteractiveWidget<Button.Action> view, Runnable action) {}
    private void followTextCaret() {
        if (placement == null || textSelection == null || !textSelection.valid()) return;
        var pane = textPane(textSelection.content);
        int column = textSelection.content.surface.columnAt(textSelection.caret.line(), textSelection.caret.offset());
        var viewport = new TextSurfaceInteraction.Viewport(state.firstVisibleIndex(), left, placement.list.contentBounds().height(), pane.width());
        var next = TextSurfaceInteraction.reveal(viewport, new TextSurfaceInteraction.Visual(textSelection.row(textSelection.caret), column), rowCount(),
            Math.max(1, textSelection.content.surface.totalColumns() + 1), 0, true, true);
        state = new ListView.State(textSelection.row(textSelection.caret), next.top()); left = next.left(); allSelected = false;
    }
    long nanosUntilRepeat(long now) { return pointer.nanosUntilRepeat(now); }
    boolean repeatIfDue(long now) {
        var event = pointer.repeatIfDue(now); if (event == null || placement == null) return false;
        placement.textPointer(event, true); return true;
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        final ListView.Placement list;
        final SearchBarView.Placement search;
        private final boolean focused;
        private final List<ToolButton> tools;
        private final long epoch;
        private final int horizontalOffset;
        Placement(Rect bounds, ListView.Placement list, SearchBarView.Placement search, boolean focused, List<ToolButton> tools, long epoch, int horizontalOffset) {
            this.bounds = bounds; this.list = list; this.search = search; this.focused = focused; this.tools = tools; this.epoch = epoch; this.horizontalOffset = horizontalOffset;
        }
        @Override public Rect bounds() { return bounds; }
        boolean textCursor() { return epoch == contentEpoch && focused && !queryFocused && textSelection != null && textSelection.valid(); }
        java.util.Optional<Point> cursor() {
            if (focused && queryFocused && search != null) return search.cursorPosition(searchFocus);
            if (!textCursor()) return java.util.Optional.empty();
            var body = list.contentBounds(); var pane = textPane(textSelection.content);
            int x = body.x() + pane.x() + textSelection.content.surface.columnAt(textSelection.caret.line(), textSelection.caret.offset()) - horizontalOffset;
            int y = body.y() + textSelection.row(textSelection.caret) - list.state().firstVisibleIndex();
            return body.contains(x, y) && x >= body.x() + pane.x() && x < body.x() + pane.rightExclusive()
                ? java.util.Optional.of(new Point(x, y)) : java.util.Optional.empty();
        }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            if (epoch != contentEpoch) return;
            for (var tool : tools) tool.view().paint(canvas, theme, new WidgetState(false, widget.enabled()));
            list.paint(canvas, theme, new WidgetState(focused && !queryFocused && widget.enabled(), widget.enabled()));
            Rect body = list.contentBounds();
            highlights.prepare(textSelection, textOptions, searchOpen() || pointer.capturing());
            int highlightColumn = textOptions.cursorColumn() && textSelection != null && textSelection.valid()
                ? textSelection.content.surface.columnAt(textSelection.caret.line(), textSelection.caret.offset()) : -1;
            int caretRow = textSelection != null && textSelection.valid() ? textSelection.row(textSelection.caret) : list.state().selectedIndex();
            for (int y = 0; y < body.height() && list.state().firstVisibleIndex() + y < rowCount(); y++) {
                int index = list.state().firstVisibleIndex() + y;
                boolean textSelected = textSelection != null && textSelection.valid() && textSelection.sourceLine(index) >= 0;
                boolean selected = index == list.state().selectedIndex() && !textSelected || allSelected;
                CellStyle base = selected ? ControlStyles.listSelection(theme, new WidgetState(focused && !queryFocused, true)) : theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
                if (!selected && rowStyle(index) != null) base = theme.resolveStyle(rowStyle(index), base);
                canvas.fill(new Rect(body.x(), body.y() + y, body.width(), 1), base);
                CellText.drawClipped(canvas, body.x(), body.y() + y, displayRow(index, horizontalOffset, body.width()), base, body.width());
                if (diffFiles() != null) for (var span : diffFiles().spans(index)) if (!selected) {
                    var style = theme.resolveStyle(span.role(), base);
                    canvas.fill(new Rect(body.x() + span.column(), body.y() + y, span.width(), 1), style);
                    CellText.drawClipped(canvas, body.x() + span.column(), body.y() + y, CellText.clip(diffFiles().gutter(index), span.column(), span.width()), style, span.width());
                }
                for (int side = 0; side < 2; side++) {
                    if (side == 1 && (diffFiles() == null || !diffFiles().parallelRow(index))) continue;
                    var content = textContent(index, side == 0); if (content == null) continue;
                    int line = textLine(content, index); var pane = textPane(content);
                    var role = diffFiles() == null ? null : diffFiles().styleAt(index, pane.x());
                    CellStyle textBase = selected || role == null ? base : theme.resolveStyle(role, theme.resolveStyle(WidgetThemeKeys.MODAL_BODY));
                    int[] range = textSelected && textSelection.content == content ? textSelection.range(index) : null;
                    var selectionStyle = theme.resolveStyle(WidgetThemeKeys.TEXT_SELECTION, ControlStyles.listSelection(theme, new WidgetState(focused && !queryFocused, true)));
                    int from = content.surface.positionAt(new TextSurfaceInteraction.Visual(line, horizontalOffset)).offset();
                    int to = content.surface.positionAt(new TextSurfaceInteraction.Visual(line, horizontalOffset + pane.width() + 1)).offset();
                    var automatic = highlights.selection.matches(content, line, content.text(line), from, to, false);
                    int activeColumn = highlightColumn >= 0 && (content == textSelection.content
                        || content.diff != null && content.diff == textSelection.content.diff && content.file == textSelection.content.file) ? highlightColumn : -1;
                    content.surface.paint(canvas, line, body.y() + y, body.x() + pane.x(), pane.width(), horizontalOffset, textBase, (start, end, style) -> {
                        if (highlights.partner(content, line, start, end)) style = theme.resolveStyle(WidgetThemeKeys.SEARCH_MATCH);
                        if (SelectionMatches.intersects(automatic, start, end)) style = theme.resolveStyle(WidgetThemeKeys.SEARCH_MATCH);
                        var hit = searchOpen() ? searchState.intersecting(content, line, start, end) : null;
                        if (hit != null && hit == searchState.active()) return theme.resolveStyle(WidgetThemeKeys.SEARCH_CURRENT_MATCH);
                        if (range != null && start < range[1] && end > range[0]) return selectionStyle;
                        if (hit != null) return theme.resolveStyle(WidgetThemeKeys.SEARCH_MATCH);
                        return style;
                    }, activeColumn);
                    var active = searchState.active();
                    boolean emptyHit = searchOpen() && active != null && active.content() == content && active.line() == line && active.start() == active.end();
                    boolean emptyCaret = textSelected && textSelection.content == content && !textSelection.range() && textSelection.caret.line() == line;
                    if (emptyHit || emptyCaret) {
                        int offset = emptyHit ? active.start() : textSelection.caret.offset();
                        if (offset == content.text(line).length()) {
                            int column = content.surface.columnAt(line, offset) - horizontalOffset;
                            if (column >= 0 && column < pane.width()) {
                                var style = emptyHit ? theme.resolveStyle(WidgetThemeKeys.SEARCH_CURRENT_MATCH)
                                    : textBase;
                                canvas.put(body.x() + pane.x() + column, body.y() + y, " ", style);
                            }
                        }
                    }
                }
                if (!selected) for (var cell : rowDecorations(index)) {
                    boolean fixed = textContent(index, false) != null || textContent(index, true) != null;
                    int x = cell.column() - (fixed ? 0 : horizontalOffset); if (x < 0 || x >= body.width()) continue;
                    var accent = theme.resolveStyle(cell.role());
                    var role = diffFiles() == null ? rowStyle(index) : diffFiles().styleAt(index, cell.column());
                    var under = role == null ? base : theme.resolveStyle(role, base);
                    var ink = accent.fg() == dev.tuiframe.style.CellColor.DEFAULT ? under.fg() : accent.fg();
                    canvas.put(body.x() + x, body.y() + y, cell.glyph(), new CellStyle(ink, under.bg(), accent.bold(), accent.underline(), under.inverse()));
                }
                if (textOptions.activeLineNumber() && textOptions.lineNumbers() && index == caretRow) {
                    var style = theme.resolveStyle(WidgetThemeKeys.TEXT_LINE_NUMBER_ACTIVE);
                    var ranges = diffFiles() == null && textContent(index, true) != null
                        ? List.of(new Rect(0, 0, 5, 1)) : diffFiles() == null ? List.<Rect>of() : diffFiles().numberRanges(index);
                    if (ranges.isEmpty()) continue;
                    String gutter = diffFiles() == null ? rowLabel(index) : diffFiles().gutter(index);
                    for (var range : ranges) {
                        int start = body.x() + range.x(), width = Math.min(range.width(), body.rightExclusive() - start);
                        if (width <= 0) continue;
                        canvas.fill(new Rect(start, body.y() + y, width, 1), style);
                        CellText.drawClipped(canvas, start, body.y() + y, CellText.clip(gutter, range.x(), width), style, width);
                    }
                }
            }
            if (search != null) {
                var field = search.fieldPlacement(SearchFocus.FIND).orElseThrow();
                CellText.drawClipped(canvas, bounds.x(), field.bounds().y(), SearchBarView.FIND_LABEL, theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), bounds.width());
                if (focused && queryFocused) search.activate(searchFocus); else searchFocus.deactivate(id);
                search.paint(canvas, theme, searchFocus); search.paintPopup(canvas, theme);
            }
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            clicks.beforeInput(event);
            if (epoch != contentEpoch) return InteractionResult.handled();
            if (pointer.capturing() && event instanceof PointerEvent mouse && (mouse.kind() == PointerEvent.Kind.MOVE || mouse.kind() == PointerEvent.Kind.DRAG || mouse.kind() == PointerEvent.Kind.RELEASE)) return textPointer(mouse, true);
            if (event instanceof PointerEvent) for (var tool : tools) {
                var result = tool.view().handle(event, context);
                if (result.output().isPresent()) { tool.action().run(); return InteractionResult.handled(); }
            }
            if (event instanceof PointerEvent mouse && mouse.kind() == PointerEvent.Kind.PRESS && bounds.contains(mouse.column(), mouse.row())) queryFocused = search != null && (search.popupOpen() || !list.bounds().contains(mouse.column(), mouse.row()));
            if (search != null && (queryFocused || event instanceof PointerEvent mouse && !list.bounds().contains(mouse.column(), mouse.row()))) {
                boolean captured = query.mouseSelecting();
                var result = SearchInputRouter.route(searchFocus, search, event); applySearchAction(result.action());
                if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ENTER && searchFocus.focused().orElse(null) == SearchFocus.FIND && result.action() == SearchBarView.Action.FIND_NEXT) queryFocused = false;
                if (result.consumed()) return InteractionResult.<ListView.Action>handled().withPointerCapture(query.mouseSelecting() ? PointerCaptureRequest.ACQUIRE : captured ? PointerCaptureRequest.RELEASE : PointerCaptureRequest.NONE);
            }
            if (event instanceof KeyStroke key && key.modifiers().contains(KeyStroke.Modifier.ALT) && (key.key() == KeyStroke.Key.ARROW_UP || key.key() == KeyStroke.Key.ARROW_DOWN)) { nextHunk(key.key() == KeyStroke.Key.ARROW_UP); return InteractionResult.handled(); }
            if (!queryFocused) {
                if (event instanceof PointerEvent mouse && mouse.kind() == PointerEvent.Kind.PRESS && mouse.button() == PointerEvent.Button.LEFT && list.contentBounds().contains(mouse.column(), mouse.row())) {
                    int row = list.state().firstVisibleIndex() + mouse.row() - list.contentBounds().y();
                    boolean before = diffFiles() != null && diffFiles().parallel() && mouse.column() - list.contentBounds().x() < (contentWidth - 1) / 2;
                    if (textContent(row, before) != null) return textPointer(mouse, false);
                    clearTextSelection();
                }
                if (event instanceof KeyStroke key && navigation(key)) {
                    if ((textSelection == null || !textSelection.valid()) && key.modifiers().contains(KeyStroke.Modifier.SHIFT)) {
                        var content = textContent(selectedIndex(), beforeSelected());
                        if (content != null) { textSelection = new GitTextSelection(GitTextTab.this, content); textSelection.point(selectedIndex(), 0, 0, false); }
                    }
                    if (textSelection != null && textSelection.valid()) { searchState.clearActive(); textSelection.key(key, Math.max(1, list.contentBounds().height())); followTextCaret(); return InteractionResult.handled(); }
                }
                if (extraInput(event)) return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ARROW_LEFT || key.key() == KeyStroke.Key.ARROW_RIGHT)) {
                panHorizontal(key.key() == KeyStroke.Key.ARROW_LEFT ? -8 : 8); return InteractionResult.handled();
            }
            if (event instanceof PointerEvent mouse && (mouse.kind() == PointerEvent.Kind.SCROLL_LEFT || mouse.kind() == PointerEvent.Kind.SCROLL_RIGHT)) {
                panHorizontal(mouse.kind() == PointerEvent.Kind.SCROLL_LEFT
                    ? -ScrollInteraction.TEXT_WHEEL_STEP : ScrollInteraction.TEXT_WHEEL_STEP);
                return InteractionResult.handled();
            }
            TuiInputEvent listEvent = event;
            if (event instanceof KeyStroke key && key.modifiers().equals(java.util.Set.of(KeyStroke.Modifier.CTRL)) && (key.key() == KeyStroke.Key.HOME || key.key() == KeyStroke.Key.END)) listEvent = KeyStroke.of(key.key());
            var result = list.handle(listEvent, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) { state = selectableState(changed.state(), Integer.compare(changed.state().selectedIndex(), state.selectedIndex())); allSelected = false; }
                else if (action instanceof ListView.ItemPressed item) {
                    state = selectableState(item.state(), -1); allSelected = false; long now = System.nanoTime();
                    if (diffFiles() != null && event instanceof PointerEvent mouse) diffFiles().pointerSide(state.selectedIndex(), mouse.column() - list.contentBounds().x());
                    if (event instanceof PointerEvent mouse && singleClickActivates(state.selectedIndex(), mouse, list.contentBounds())) { clicks.cancel(); if (canActivate()) activate(state.selectedIndex()); }
                    else if (clicks.press(state.selectedIndex(), now) && canActivate() && doubleClickActivates()) activate(state.selectedIndex());
                } else if (action instanceof ListView.Activated && canActivate()) activate(selectedIndex());
            });
            return result;
        }
        private void panHorizontal(int delta) {
            var content = selectedContent();
            int width = content == null ? contentWidth : textPane(content).width();
            int total = content != null ? content.surface.totalColumns()
                : rowCount() == 0 ? 0 : CellText.width(rowLabel(Math.clamp(selectedIndex(), 0, rowCount() - 1)));
            left = TextSurfaceInteraction.scrollBy(new TextSurfaceInteraction.Viewport(state.firstVisibleIndex(), left,
                list.contentBounds().height(), width), rowCount(), total, 0, delta).left();
        }
        private ListView.State selectableState(ListView.State requested, int direction) {
            int selected = requested.selectedIndex(); if (selected < 0 || selectableRow(selected)) return requested;
            int step = direction > 0 ? 1 : -1, at = selected;
            while (at >= 0 && at < rowCount() && !selectableRow(at)) at += step;
            if (at < 0 || at >= rowCount()) { at = selected; while (at >= 0 && at < rowCount() && !selectableRow(at)) at -= step; }
            if (at < 0 || at >= rowCount()) return requested;
            int first = requested.firstVisibleIndex(), height = list.contentBounds().height();
            if (height > 0) first = Math.max(0, at < first ? at : at >= first + height ? at - height + 1 : first);
            return new ListView.State(at, first, requested.drag());
        }
        private TextSurfacePointer.Placement<Position> pointerPlacement() {
            var selection = textSelection; Rect body = list.contentBounds();
            var geometry = new TextSurfaceGeometry<Position>() {
                @Override public int totalRows() { return rowCount(); }
                @Override public int totalColumns() { return contentWidth; }
                @Override public int rowWidth(int row) { return contentWidth; }
                @Override public TextSurfaceInteraction.Visual visualPosition(Position position) { return new TextSurfaceInteraction.Visual(selection.row(position), textPane(selection.content).x() + selection.content.surface.columnAt(position.line(), position.offset()) - horizontalOffset); }
                @Override public Position positionAt(TextSurfaceInteraction.Visual visual) { return selection.position(visual.row(), visual.column(), horizontalOffset); }
                @Override public TextSurfaceInteraction.Visual normalize(TextSurfaceInteraction.Visual visual) { return visualPosition(positionAt(visual)); }
                @Override public int previousColumn(int row, int column) {
                    var position = positionAt(new TextSurfaceInteraction.Visual(row, column));
                    var surface = selection.content.surface;
                    return textPane(selection.content).x() + surface.previousColumn(position.line(), surface.columnAt(position.line(), position.offset())) - horizontalOffset;
                }
                @Override public int nextColumn(int row, int column) {
                    var position = positionAt(new TextSurfaceInteraction.Visual(row, column));
                    var surface = selection.content.surface;
                    return textPane(selection.content).x() + surface.nextColumn(position.line(), surface.columnAt(position.line(), position.offset())) - horizontalOffset;
                }
            };
            return new TextSurfacePointer.Placement<>(body, ScrollLayout.vertical(body, 0), null, null, geometry,
                new TextSurfaceInteraction.Viewport(state.firstVisibleIndex(), 0, body.height(), body.width()), rowCount(), body.width(),
                new TextSurfacePointer.Policy(true, true, true, true, 6, 50_000_000L, ClickTracker.DOUBLE_CLICK_NANOS));
        }
        private InteractionResult<ListView.Action> textPointer(PointerEvent mouse, boolean captured) {
            Rect body = list.contentBounds();
            if (!captured) {
                int index = list.state().firstVisibleIndex() + mouse.row() - body.y();
                boolean before = diffFiles() != null && diffFiles().parallel() && mouse.column() - body.x() < (contentWidth - 1) / 2;
                var content = textContent(index, before); if (content == null) return InteractionResult.handled();
                if (textSelection == null || !textSelection.valid() || textSelection.content != content) {
                    pointer.cancel(); textSelection = new GitTextSelection(GitTextTab.this, content);
                }
                if (diffFiles() != null) diffFiles().selectBefore(textSelection.content.before);
            }
            if (textSelection == null || !textSelection.valid()) { pointer.cancel(); return InteractionResult.<ListView.Action>handled().withPointerCapture(PointerCaptureRequest.RELEASE); }
            var before = textSelection.caret; int top = state.firstVisibleIndex(), priorLeft = left;
            var frame = pointerPlacement(); long now = System.nanoTime();
            var result = pointer.handle(frame, mouse, mouse.modifiers().contains(KeyStroke.Modifier.SHIFT), now);
            if (result.action() == TextSurfacePointer.Action.FINISH) textSelection.finishWordGesture();
            if (result.target() != null) {
                if (result.action() == TextSurfacePointer.Action.WORD
                    || result.action() == TextSurfacePointer.Action.EXTEND && textSelection.wordGesture())
                    textSelection.word(result.target(), result.action() == TextSurfacePointer.Action.EXTEND);
                else textSelection.select(result.target(), result.action() == TextSurfacePointer.Action.EXTEND);
            }
            state = new ListView.State(textSelection.row(textSelection.caret), result.viewport().top());
            clicks.cancel(); allSelected = false; searchState.clearActive(); if (result.target() != null) followTextCaret();
            pointer.afterDrag(frame, mouse, !before.equals(textSelection.caret) || top != state.firstVisibleIndex() || priorLeft != left, now);
            return InteractionResult.<ListView.Action>handled().withPointerCapture(pointer.capturing() ? PointerCaptureRequest.ACQUIRE : PointerCaptureRequest.RELEASE);
        }
        @Override public boolean pointerCaptureActive() { return pointer.capturing() || list.pointerCaptureActive() || query.mouseSelecting(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            pointer.cancel(); query.cancelMouseSelection(); var result = list.cancelPointerCapture(reason);
            if (epoch == contentEpoch) result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            return result;
        }
    }
    private static boolean navigation(KeyStroke key) {
        return switch (key.key()) { case ARROW_LEFT, ARROW_RIGHT, ARROW_UP, ARROW_DOWN, HOME, END, PAGE_UP, PAGE_DOWN -> true; default -> false; };
    }
    @Override public void close() {
        if (closed) return;
        closed = true; contentEpoch++;
        pointer.cancel(); query.cancelMouseSelection(); searchMode.dismissPopup(); searchState.invalidate(); highlights.close();
        if (diffFiles() != null) diffFiles().closeText(); textSelection = null; placement = null; ui.close();
    }
}
