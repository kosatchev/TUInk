package dev.tuink.tui;

import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.document.PresentationGroupId;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.*;
import java.util.Locale;
import java.util.function.Consumer;

/** Shared text/list surface for read-only Git projections; no editing document or save owner. */
abstract class GitTextTab implements WindowTab {
    private final PresentationId id = new PresentationId(java.util.UUID.randomUUID().toString());
    private final PresentationGroupId group = new PresentationGroupId(java.util.UUID.randomUUID().toString());
    private final TabUiState ui = new TabUiState();
    final long repositoryGeneration;
    java.nio.file.Path repositoryDirectory;
    boolean contextCurrent = true;
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
    private final Consumer<String> copy;
    private ListView.State state;
    private int left;
    private boolean allSelected;
    private GitDiffSelection textSelection;
    boolean queryFocused;
    Placement placement;
    private dev.tuink.tui.flow.DiffLayout diffMode = dev.tuink.tui.flow.DiffLayout.UNIFIED;
    dev.tuink.tui.flow.DiffLayout diffMode() { return diffMode; }
    void diffLayout(dev.tuink.tui.flow.DiffLayout value) {
        diffMode = value;
        if (diffFiles() != null) diffFiles().mode(value);
    }

    GitTextTab(long repositoryGeneration, Consumer<String> copy) {
        this.repositoryGeneration = repositoryGeneration; this.copy = copy; state = ListView.State.initial();
    }
    abstract int rowCount();
    abstract String rowLabel(int index);
    abstract String status();
    boolean selectableRow(int index) { return true; }
    WidgetStyleRole rowStyle(int index) { return null; }
    boolean singleClickActivates(int index, PointerEvent event, Rect content) { return false; }
    GitDiffFiles diffFiles() { return null; }
    void prepareWidth(int width) {}
    record DecorationCell(int column, String glyph, WidgetStyleRole role) {}
    record StyleSpan(int column, int width, WidgetStyleRole role) {}
    java.util.List<DecorationCell> rowDecorations(int index) { return java.util.List.of(); }
    String copyRow(int index) { return rowLabel(index); }
    String searchRow(int index) { return rowLabel(index); }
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
    void resetRows(int selected) { contentEpoch++; pressed = -1; allSelected = false; textSelection = null; left = 0; state = new ListView.State(selected, 0); }
    void adoptDiffRows(GitDiffFiles view, java.util.List<GitDiffFiles.Row> previous) {
        if (diffFiles() != view) return;
        var selected = state.selectedIndex() >= 0 && state.selectedIndex() < previous.size() ? previous.get(state.selectedIndex()) : null;
        var first = state.firstVisibleIndex() >= 0 && state.firstVisibleIndex() < previous.size() ? previous.get(state.firstVisibleIndex()) : null;
        int selection = selected == null ? view.firstFile() : view.index(selected.key(), selected.file());
        int top = first == null ? state.firstVisibleIndex() : view.index(first.key(), first.file());
        contentEpoch++; pressed = -1; allSelected = false; state = new ListView.State(selection, Math.max(0, top));
        if (textSelection != null) {
            textSelection.dragging = false;
            if (!textSelection.valid()) textSelection = null;
        }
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
        if (first >= 0) select(chosen < 0 ? reverse ? last : first : chosen);
    }
    @Override public PresentationId presentationId() { return id; }
    @Override public PresentationGroupId groupId() { return group; }
    @Override public TabUiState uiState() { return ui; }
    boolean searchOpen() { return ui.projectionSearch; }
    @Override public PresentationCommands commands() {
        return new PresentationCommands(action -> {
            if (action == PresentationCommands.CopyAction.SELECT_ALL && diffFiles() != null) {
                textSelection = createTextSelection(selectedIndex(), diffFiles().beforeSelected());
                if (textSelection != null) textSelection.all();
                allSelected = false;
            } else if (action == PresentationCommands.CopyAction.SELECT_ALL) allSelected = true;
            else if (diffFiles() == null || textSelection != null && textSelection.valid()
                || diffFiles().textSource(selectedIndex(), diffFiles().beforeSelected()) >= 0) copy.accept(copiedText());
        }, action -> {
            switch (action) {
                case OPEN -> { ui.projectionSearch = true; queryFocused = true; query.selectAll(); }
                case CLOSE -> { ui.projectionSearch = false; queryFocused = false; }
                case NEXT -> find(false);
                case PREVIOUS -> find(true);
            }
        }, null, null, sourcePort(), canActivate() ? () -> activate(selectedIndex()) : null, null);
    }
    String copiedText() {
        if (diffFiles() != null) {
            if (textSelection != null && textSelection.valid()) return textSelection.copied();
            int source = diffFiles().textSource(selectedIndex(), diffFiles().beforeSelected());
            var diff = diffFiles().diff(selectedIndex());
            return source >= 0 && diff != null ? diff.rows().get(source).text() : "";
        }
        return allSelected ? copyAll() : rowCount() == 0 ? "" : copyRow(Math.max(0, Math.min(selectedIndex(), rowCount() - 1)));
    }
    boolean clearTextSelection() { if (textSelection == null) return false; textSelection = null; return true; }
    private GitDiffSelection createTextSelection(int index, boolean before) {
        var view = diffFiles(); if (view == null) return null;
        var row = view.row(index); if (row == null || row.file() < 0 || !view.expanded(row.file()) || view.fileDiff(row.file()) == null) return null;
        var selection = new GitDiffSelection(view, row.file(), before);
        return selection.valid() ? selection : null;
    }
    void find(boolean reverse) {
        if (query.text().isEmpty()) return;
        textSelection = null;
        String needle = query.text().toLowerCase(Locale.ROOT); int count = rowCount();
        for (int offset = 1; offset <= count; offset++) {
            int row = Math.floorMod(state.selectedIndex() + (reverse ? -offset : offset), count);
            if (selectableRow(row) && searchRow(row).toLowerCase(Locale.ROOT).contains(needle)) {
                select(row); if (diffFiles() != null) diffFiles().searchSide(row, needle); return;
            }
        }
    }
    void select(int row) { allSelected = false; state = new ListView.State(row, Math.max(0, row - 2)); }
    void scroll(TuiInputEvent event) { if (placement != null) placement.handle(event, new FocusContext(true, true, FocusSpace.root(placement.bounds()))); }
    private String displayRow(int index, int offset, int width) {
        return diffFiles() == null ? CellText.clip(rowLabel(index), offset, width) : diffFiles().display(index, offset, width);
    }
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
        prepareWidth(Math.max(0, body.width() - 1));
        var list = new ListView(rowCount(), row -> displayRow(row, left, Math.max(0, body.width() - 1)), state).layout(body);
        state = list.state();
        var decorations = new java.util.ArrayList<DecoratedRow>();
        var styled = new java.util.ArrayList<StyledRow>();
        var spans = new java.util.ArrayList<StyledRow>();
        Rect content = list.contentBounds();
        for (int y = 0; y < content.height() && state.firstVisibleIndex() + y < rowCount(); y++) {
            int index = state.firstVisibleIndex() + y;
            var role = rowStyle(index);
            if (role != null) styled.add(new StyledRow(index, new Rect(content.x(), content.y() + y, content.width(), 1), role));
            if (diffFiles() != null) for (var span : diffFiles().spans(index))
                spans.add(new StyledRow(index, new Rect(content.x() + span.column(), content.y() + y, span.width(), 1), span.role()));
            var cells = rowDecorations(index);
            if (!cells.isEmpty()) decorations.add(new DecoratedRow(index,
                new Rect(content.x(), content.y() + y, content.width(), 1), java.util.List.copyOf(cells)));
        }
        placement = new Placement(bounds, list, OpeningFrameComposition.prepareSearch(searchBounds, query,
            "Enter next · Esc close", focused && queryFocused), focused, java.util.List.copyOf(toolButtons), contentEpoch, left,
            java.util.List.copyOf(decorations), java.util.List.copyOf(styled), java.util.List.copyOf(spans));
        return placement;
    }
    private record ToolButton(PlacedInteractiveWidget<Button.Action> view, Runnable action) {}
    private record DecoratedRow(int index, Rect bounds, java.util.List<DecorationCell> cells) {}
    private record StyledRow(int index, Rect bounds, WidgetStyleRole role) {}
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final Rect bounds;
        final ListView.Placement list;
        final OpeningFrameComposition.SearchLine search;
        private final boolean focused;
        private final java.util.List<ToolButton> tools;
        private final long epoch;
        private final int horizontalOffset;
        private final java.util.List<DecoratedRow> decorations;
        private final java.util.List<StyledRow> styled;
        private final java.util.List<StyledRow> spans;
        Placement(Rect bounds, ListView.Placement list, OpeningFrameComposition.SearchLine search, boolean focused, java.util.List<ToolButton> tools, long epoch, int horizontalOffset,
            java.util.List<DecoratedRow> decorations, java.util.List<StyledRow> styled, java.util.List<StyledRow> spans) {
            this.bounds = bounds; this.list = list; this.search = search; this.focused = focused; this.tools = tools; this.epoch = epoch;
            this.horizontalOffset = horizontalOffset;
            this.decorations = decorations;
            this.styled = styled;
            this.spans = spans;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState widget) {
            if (epoch != contentEpoch) return;
            for (var tool : tools) tool.view().paint(canvas, theme, new WidgetState(false, widget.enabled()));
            list.paint(canvas, theme, new WidgetState(focused && !queryFocused && widget.enabled(), widget.enabled()));
            boolean textSelected = textSelection != null && textSelection.valid();
            boolean plainSelectedRow = textSelected && textSelection.sourceLine(list.state().selectedIndex()) >= 0;
            if (plainSelectedRow) {
                int y = list.contentBounds().y() + list.state().selectedIndex() - list.state().firstVisibleIndex();
                var row = new Rect(list.contentBounds().x(), y, list.contentBounds().width(), 1);
                var style = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
                canvas.fill(row, style);
                CellText.drawClipped(canvas, row.x(), row.y(), displayRow(list.state().selectedIndex(), horizontalOffset, row.width()), style, row.width());
            }
            if (!allSelected) {
                var body = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
                for (var row : styled) if (row.index() != list.state().selectedIndex() || plainSelectedRow) {
                    var style = theme.resolveStyle(row.role(), body);
                    canvas.fill(row.bounds(), style);
                    CellText.drawClipped(canvas, row.bounds().x(), row.bounds().y(),
                        displayRow(row.index(), horizontalOffset, row.bounds().width()), style, row.bounds().width());
                }
                for (var span : spans) if (span.index() != list.state().selectedIndex() || plainSelectedRow) {
                    var style = theme.resolveStyle(span.role(), body);
                    canvas.fill(span.bounds(), style);
                    int column = span.bounds().x() - list.contentBounds().x();
                    String text = displayRow(span.index(), horizontalOffset, list.contentBounds().width());
                    CellText.drawClipped(canvas, span.bounds().x(), span.bounds().y(),
                        CellText.clip(text, column, span.bounds().width()), style, span.bounds().width());
                }
            }
            if (allSelected) {
                var style = ControlStyles.listSelection(theme, new WidgetState(focused, true));
                Rect body = list.contentBounds();
                for (int y = 0; y < body.height() && state.firstVisibleIndex() + y < rowCount(); y++) {
                    canvas.fill(new Rect(body.x(), body.y() + y, body.width(), 1), style);
                    CellText.drawClipped(canvas, body.x(), body.y() + y, displayRow(state.firstVisibleIndex() + y, horizontalOffset, body.width()), style, body.width());
                }
            }
            if (!allSelected) {
                var body = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
                for (var row : decorations) if (row.index() != list.state().selectedIndex() || plainSelectedRow) for (var cell : row.cells()) {
                    boolean parallel = diffFiles() != null && diffFiles().parallelRow(row.index());
                    int x = cell.column() - (parallel ? 0 : horizontalOffset);
                    if (x < 0 || x >= row.bounds().width()) continue;
                    var accent = theme.resolveStyle(cell.role());
                    var role = diffFiles() == null ? rowStyle(row.index()) : diffFiles().styleAt(row.index(), cell.column());
                    var base = role == null ? body : theme.resolveStyle(role, body);
                    var ink = accent.fg() == CellColor.DEFAULT ? base.fg() : accent.fg();
                    canvas.put(row.bounds().x() + x, row.bounds().y(), cell.glyph(),
                        new CellStyle(ink, base.bg(), accent.bold(), accent.underline(), base.inverse()));
                }
            }
            if (textSelected) paintTextSelection(canvas, theme);
            if (search != null) {
                CellText.drawClipped(canvas, search.labelBounds().x(), search.labelBounds().y(), "Find: ", theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.labelBounds().width());
                search.field().paint(canvas, theme, new WidgetState(focused && queryFocused, true));
                CellText.drawClipped(canvas, search.hintBounds().x(), search.hintBounds().y(), search.hint(), theme.resolveStyle(WidgetThemeKeys.MODAL_BODY), search.hintBounds().width());
            }
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (epoch != contentEpoch) return InteractionResult.handled();
            if (textSelection != null && textSelection.dragging && event instanceof PointerEvent pointer
                && (pointer.kind() == PointerEvent.Kind.MOVE || pointer.kind() == PointerEvent.Kind.DRAG || pointer.kind() == PointerEvent.Kind.RELEASE))
                return textPointer(pointer, true);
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
            if (!queryFocused && diffFiles() != null) {
                if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                    && pointer.button() == PointerEvent.Button.LEFT && list.contentBounds().contains(pointer.column(), pointer.row())) {
                    int index = list.state().firstVisibleIndex() + pointer.row() - list.contentBounds().y();
                    boolean before = diffFiles().parallel() && pointer.column() - list.contentBounds().x() < (diffFiles().width() - 1) / 2;
                    if (diffFiles().textSource(index, before) >= 0) return textPointer(pointer, false);
                    textSelection = null;
                }
                if (event instanceof KeyStroke key && (key.key() == KeyStroke.Key.ARROW_LEFT || key.key() == KeyStroke.Key.ARROW_RIGHT
                    || key.key() == KeyStroke.Key.ARROW_UP || key.key() == KeyStroke.Key.ARROW_DOWN || key.key() == KeyStroke.Key.HOME
                    || key.key() == KeyStroke.Key.END || key.key() == KeyStroke.Key.PAGE_UP || key.key() == KeyStroke.Key.PAGE_DOWN)) {
                    if (textSelection == null && key.modifiers().contains(KeyStroke.Modifier.SHIFT)
                        && diffFiles().textSource(selectedIndex(), diffFiles().beforeSelected()) >= 0) {
                        textSelection = createTextSelection(selectedIndex(), diffFiles().beforeSelected());
                        if (textSelection != null) textSelection.point(selectedIndex(), 0, 0, false);
                    }
                    if (textSelection != null && textSelection.valid()) {
                        textSelection.key(key, Math.max(1, list.contentBounds().height())); followTextCaret();
                        return InteractionResult.handled();
                    }
                }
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
                if (action instanceof ListView.StateChanged changed) {
                    state = selectableState(changed.state(), Integer.compare(changed.state().selectedIndex(), state.selectedIndex())); allSelected = false;
                }
                else if (action instanceof ListView.ItemPressed item) {
                    state = selectableState(item.state(), -1); allSelected = false; long now = System.nanoTime();
                    if (diffFiles() != null && event instanceof PointerEvent pointer)
                        diffFiles().pointerSide(state.selectedIndex(), pointer.column() - list.contentBounds().x());
                    if (event instanceof PointerEvent pointer && singleClickActivates(state.selectedIndex(), pointer, list.contentBounds())) {
                        pressed = -1; if (canActivate()) activate(state.selectedIndex());
                    } else if (pressed == state.selectedIndex() && now - pressedAt < 400_000_000L) { pressed = -1; if (canActivate() && doubleClickActivates()) activate(state.selectedIndex()); }
                    else { pressed = state.selectedIndex(); pressedAt = now; }
                } else if (action instanceof ListView.Activated && canActivate()) activate(selectedIndex());
            });
            return result;
        }
        private ListView.State selectableState(ListView.State requested, int direction) {
            int selected = requested.selectedIndex();
            if (selected < 0 || selectableRow(selected)) return requested;
            int step = direction > 0 ? 1 : -1, at = selected;
            while (at >= 0 && at < rowCount() && !selectableRow(at)) at += step;
            if (at < 0 || at >= rowCount()) {
                at = selected;
                while (at >= 0 && at < rowCount() && !selectableRow(at)) at -= step;
            }
            if (at < 0 || at >= rowCount()) return requested;
            int first = requested.firstVisibleIndex(), height = list.contentBounds().height();
            if (height > 0) first = Math.max(0, at < first ? at : at >= first + height ? at - height + 1 : first);
            return new ListView.State(at, first, requested.drag());
        }
        private InteractionResult<ListView.Action> textPointer(PointerEvent pointer, boolean captured) {
            Rect body = list.contentBounds();
            int first = state.firstVisibleIndex();
            if (captured && pointer.row() < body.y()) first = Math.max(0, first - 1);
            if (captured && pointer.row() >= body.bottomExclusive()) first = Math.min(Math.max(0, rowCount() - body.height()), first + 1);
            int index = Math.max(0, Math.min(rowCount() - 1, first + Math.max(0, Math.min(body.height() - 1, pointer.row() - body.y()))));
            int column = pointer.column() - body.x();
            if (!captured) {
                boolean before = diffFiles().parallel() && column < (diffFiles().width() - 1) / 2;
                if (!pointer.modifiers().contains(KeyStroke.Modifier.SHIFT) || textSelection == null || !textSelection.valid())
                    textSelection = createTextSelection(index, before);
                if (textSelection == null) return InteractionResult.handled();
                diffFiles().selectBefore(textSelection.before);
            }
            textSelection.point(index, column, horizontalOffset, captured || pointer.modifiers().contains(KeyStroke.Modifier.SHIFT));
            boolean released = pointer.kind() == PointerEvent.Kind.RELEASE;
            textSelection.dragging = !released; pressed = -1; allSelected = false;
            state = new ListView.State(textSelection.row(textSelection.caret), first);
            return InteractionResult.<ListView.Action>handled().withPointerCapture(released ? PointerCaptureRequest.RELEASE : PointerCaptureRequest.ACQUIRE);
        }
        private void followTextCaret() {
            int selected = textSelection.row(textSelection.caret), first = state.firstVisibleIndex(), height = list.contentBounds().height();
            if (selected < first) first = selected;
            if (height > 0 && selected >= first + height) first = selected - height + 1;
            state = new ListView.State(selected, Math.max(0, first)); allSelected = false;
            int width = textSelection.parallel ? (diffFiles().width() - 1) / 2 - 8 : diffFiles().width() - 14;
            int column = GitDiffSelection.columnAt(textSelection.text(textSelection.caret.line()), textSelection.caret.offset());
            if (column < left) left = column;
            if (column >= left + Math.max(1, width)) left = Math.max(0, column - Math.max(1, width) + 1);
        }
        private void paintTextSelection(Canvas canvas, Theme theme) {
            var selection = textSelection; Rect body = list.contentBounds();
            var style = ControlStyles.listSelection(theme, new WidgetState(focused, true));
            int pane = selection.parallel && !selection.before ? (diffFiles().width() - 1) / 2 + 1 : 0;
            int start = pane + (selection.parallel ? 8 : 14);
            int end = selection.parallel && selection.before ? (diffFiles().width() - 1) / 2 : diffFiles().width();
            for (int y = 0; y < body.height() && list.state().firstVisibleIndex() + y < rowCount(); y++) {
                int index = list.state().firstVisibleIndex() + y, line = selection.sourceLine(index);
                int[] range = selection.range(index); if (range == null) continue;
                String raw = selection.text(line), display = safeText(raw);
                int from = GitDiffSelection.columnAt(raw, range[0]), to = GitDiffSelection.columnAt(raw, range[1]);
                if (!selection.range()) { if (line != selection.caret.line()) continue; to = from + 1; }
                int x = Math.max(start, start + from - horizontalOffset), right = Math.min(end, start + to - horizontalOffset);
                if (right <= x) continue;
                canvas.fill(new Rect(body.x() + x, body.y() + y, right - x, 1), style);
                CellText.drawClipped(canvas, body.x() + x, body.y() + y,
                    CellText.clip(display, horizontalOffset + x - start, right - x), style, right - x);
            }
        }
        @Override public boolean pointerCaptureActive() { return textSelection != null && textSelection.dragging || list.pointerCaptureActive() || search != null && search.field().pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            if (textSelection != null) textSelection.dragging = false;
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
