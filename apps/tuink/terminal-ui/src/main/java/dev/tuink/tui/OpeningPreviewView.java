package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.scroll.Scrollbar;
import dev.tuiframe.scroll.ScrollStyle;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.text.TerminalText;
import dev.tuiframe.style.CellStyle;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.PreviewCursor.Point;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.tui.ui.NotificationPresentation;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Bounded read-only opening viewport. No editing model, storage handle or worker is retained here. */
final class OpeningPreviewView implements AutoCloseable {
    record Anchor(boolean tail, int offset) {
        int line(int count) { return Math.max(0, Math.min(count - 1, tail ? count + offset : offset)); }
    }

    record Frame(DocumentOpenPreview preview, Rect body, Rect scrollbar,
                 int first, int left, int thumbRow, Scrollbar bar, int gutterWidth, AvailableText available, List<DisplayRow> rows, PreviewRange selection, boolean historyBlocked, long pageFirstLine) {}
    record DisplayRow(int index, CharSequence text, LogTailView.VisibleLine visible,
                      List<dev.tuink.core.SearchMatcher.Match> matches, int currentStart, int currentEnd, boolean clipped) {}
    private record DecorationKey(Object source, int line) {}
    private static final class Decoration {
        final CharSequence text;
        final dev.tuink.core.SearchMatcher.WindowScanner scanner;
        Decoration(CharSequence text, dev.tuink.core.SearchMatcher matcher) {
            this.text = text;
            scanner = matcher == null ? null : matcher.windowScanner();
        }
    }
    private final java.util.Map<DecorationKey, Decoration> decorations = new java.util.LinkedHashMap<>(32, .75f, true);
    private String highlightQuery = "";
    private dev.tuink.editor.search.SearchOptions highlightOptions = dev.tuink.editor.search.SearchOptions.DEFAULT;
    private dev.tuink.core.SearchMatcher highlightMatcher;
    private int selectedRow = -1, selectedStart, selectedEnd;
    private boolean allowSearchReveal = true;
    private boolean pendingSearchWork;
    private boolean highlightLimited;

    void enableSearchReveal() {
        allowSearchReveal = true;
        if (selectedRow >= 0) { reveal(selectedRow); cursor.requestSeek(selectedRow, selectedStart); }
    }
    void searchHighlight(String query, dev.tuink.editor.search.SearchOptions options, int row, int start, int end) {
        if (!highlightQuery.equals(query) || !highlightOptions.equals(options)) {
            highlightQuery = query; highlightOptions = options; decorations.clear();
            try { highlightMatcher = query.isEmpty() ? null : dev.tuink.core.SearchMatcher.compile(query, options); }
            catch (dev.tuink.core.SearchException refused) { highlightMatcher = null; }
        }
        if (row != selectedRow || start != selectedStart || end != selectedEnd) {
            selectedRow = row; selectedStart = start; selectedEnd = end;
            if (row >= 0 && allowSearchReveal) { reveal(row); cursor.requestSeek(row, start); }
        }
    }
    boolean pendingSearchWork() { return pendingSearchWork; }
    boolean highlightLimited() { return highlightLimited; }
    boolean searchRevealAllowed() { return allowSearchReveal; }


    private DocumentOpenPreview preview;
    private dev.tuink.editor.storage.DocumentReadyRange ready;
    private dev.tuink.editor.storage.log.LogFrame latestLive, displayedLive;
    private AvailableText available = AvailableText.capture(null, null, null);
    private AvailableText searchable = available;
    private AvailableText baseAvailable = available;
    private enum Projection { BASE, SEARCH, HELD }
    private Projection projection = Projection.BASE;
    private final PausedLogPrefix pausedPrefix = new PausedLogPrefix();

    private TabContent content;
    private DocumentId readId;
    private long readRevision;

    AvailableText searchAvailable() { return searchable; }

    /** Allocate only when a consumer outside this view requests a read scope. */
    TabContent content() { return content(TabContent.Window.NONE); }

    TabContent content(TabContent.Window window) {
        if (readId == null) readId = new DocumentId(UUID.randomUUID().toString());
        if (content == null || content.window() != window)
            content = TabContent.capture(readId, ++readRevision, searchable, window);
        return content;
    }

    void displaySearchProjection(AvailableText projected) {
        if (projected == null && projection != Projection.SEARCH) return;
        projection = projected == null || projected.sameContent(baseAvailable) ? Projection.BASE : Projection.SEARCH;
        var next = projection == Projection.BASE ? baseAvailable : projected;
        if (next == available) return;
        Anchor before = anchor();
        if (!next.sameContent(available)) resetSelection();
        available = next;
        restore(before);
        selectedRow = -1;
    }
    /** Closing Find leaves the displayed immutable result in place until explicit Home/End navigation. */
    void finishSearch() {
        stopSearchReveal();
        if (projection == Projection.SEARCH) projection = Projection.HELD;
        selectedRow = -1;
    }
    private AvailableText refreshSearchable() {
        var next = AvailableText.capture(preview, ready, latestLive);
        if (!next.sameContent(searchable)) {
            searchable = next;
            content = null;
        }
        return next;
    }

    private PreviewCursor cursor = new PreviewCursor();
    private long pageFirstLine = -1;
    // A seek near EOF can be below the first visible row, even more so after a resize.
    private Point pageTarget;
    private int requestedBottom = -1;

    boolean atEnd() { return first >= maximum(); }
    boolean atPageTarget() { return pageTarget != null; }
    // A manual selection owns copying even when collapsed. Keep the byte target for repeat searches.
    boolean canHighlightPageTarget() { return atPageTarget() && cursor.anchor == null; }

    void showPage(dev.tuink.editor.storage.log.LogByteAccess.Page page,
                  dev.tuink.editor.storage.log.LogFrame source, boolean backwards) {
        pageFirstLine = page.firstLine();
        long bytes = page.end() - page.start();
        adoptReady(new dev.tuink.editor.storage.DocumentReadyRange(
            dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(page.lines()), bytes, bytes,
            source.encodingName(), source.generation(), 1, true));
        reveal(page.row());
        if (backwards) requestedBottom = page.row();
        else pageTarget = new Point(page.row(), page.column());
        if (page.column() > 0) cursor.requestSeek(page.row(), page.column());
    }

    private boolean log;
    private long blockedGeneration = -1;
    void historyBlocked(long generation) { blockedGeneration = generation; }
    private boolean following;
    private int first;
    private Scrollbar.Drag scrollbarDrag;
    private boolean selecting;
    private Frame frame;

    /** A clamped move can leave the exact byte target well below the top of the page. */
    private void scrollTo(int row) {
        int next = Math.max(0, Math.min(row, maximum()));
        if (next != first) pageTarget = null;
        first = next;
    }

    private void cancelSeek() {
        cursor = cursor.stopMovement();
    }
    private void stopSearchReveal() { allowSearchReveal = false; cancelSeek(); }
    private void moveToEnd() {
        first = maximum(); cursor.caret = new Point(Math.max(0, total() - 1), Integer.MAX_VALUE);
    }

    void wakeup(Runnable signal) { cursor.cache.wakeup(signal); pausedPrefix.wakeup(signal); }
    boolean collect() {
        boolean changed = cursor.collect(available, contentWidth(), this::revealCaret);
        if (pausedPrefix.collect()) {
            refreshAvailable(); changed = true;
        }
        return changed;
    }
    boolean busy() { return cursor.pending() || cursor.cache.busy() || pausedPrefix.busy(); }
    boolean acceptsInput() { return cursor.acceptsInput(); }
    boolean selectionPending() { return cursor.pending(); }
    SystemClipboardController.Preparation captureSelection(java.util.function.Consumer<PreviewRange> copy) {
        return cursor.capture(available, contentWidth(), copy);
    }
    void logMode() { log = true; following = true; }
    boolean following() { return following; }
    AvailableText available() { return available; }
    int first() { return first; }
    void reveal(int row) {
        if (pageTarget != null && row != pageTarget.row()) pageTarget = null;
        following = false;
        first = Math.max(0, Math.min(row, maximum()));
    }
    void pause() { following = false; }
    void resumeFollowing() {
        following = true; displayedLive = latestLive;
        refreshBase();
        returnToBase();
        cursor.left = 0;
        moveToEnd();
    }

    boolean adopt(DocumentOpenPreview next) {
        if (preview == next) return false;
        preview = next; refreshAvailable();
        return true;
    }

    boolean adoptReady(dev.tuink.editor.storage.DocumentReadyRange next) {
        if (next == null || ready == next) return false;
        ready = next; refreshAvailable();
        return true;
    }

    boolean adoptLive(dev.tuink.editor.storage.log.LogFrame next) {
        if (latestLive == next) return false;
        latestLive = next;
        if (!dragging() && (following || displayedLive == null)) {
            displayedLive = next;
            refreshAvailable();
        } else refreshSearchable();
        return true;
    }

    private void refreshAvailable() {
        refreshBase();
        applyProgress();
    }

    private void refreshBase() {
        var latest = refreshSearchable();
        // Ctrl+Home selects a new frame once. Subsequent history updates can only fill its missing ranges.
        if (log && !following && displayedLive != null && baseAvailable.tailIdentity == displayedLive) {
            baseAvailable = pausedPrefix.extend(baseAvailable, displayedLive, preview, ready);
        } else {
            pausedPrefix.clear();
            baseAvailable = displayedLive == latestLive ? latest : AvailableText.capture(preview, ready, displayedLive);
        }
    }

    /** A document jump starts a new selection even when the displayed snapshot has not changed. */
    private void returnToBase() {
        resetSelection();
        projection = Projection.BASE;
        available = baseAvailable;
    }

    /** Only the already indexed head keeps its row coordinates while a gap is filled. */
    private boolean stableHeadSelection() {
        return !available.complete && available.sameDecoding(baseAvailable) && available.sameTail(baseAvailable)
            && available.observedBytes == baseAvailable.observedBytes && available.readyBytes <= baseAvailable.readyBytes
            && available.headCount() <= baseAvailable.headCount()
            && cursor.anchor.row() < available.headCount() && cursor.caret.row() < available.headCount()
            && cursor.anchor.offset() != Integer.MAX_VALUE && cursor.caret.offset() != Integer.MAX_VALUE;
    }

    private void applyProgress() {
        if (dragging() || cursor.pending() || projection != Projection.BASE || available == baseAvailable) return;
        if (cursor.anchor != null && !stableHeadSelection()) return;
        Anchor before = following ? null : anchor();
        available = baseAvailable;
        if (before == null) moveToEnd();
        else restore(before);
    }
    private void restore(Anchor anchor) {
        first = anchor.tail() ? Math.max(0, available.count() + anchor.offset()) : anchor.offset();
    }
    DocumentOpenPreview preview() { return preview; }
    boolean dragging() { return scrollbarDrag != null || selecting; }
    void cancelDrag() { scrollbarDrag = null; selecting = false; applyProgress(); }

    PreviewRange selection() {
        if (cursor.anchor != null) return cursor.selection(available);
        if (selectedRow < 0 || selectedRow >= total() || available.isGap(selectedRow) || selectedStart < 0) return null;
        return new PreviewRange(available, selectedRow, selectedStart, selectedRow, selectedEnd);
    }

    private void resetSelection() {
        cancelSeek();
        cursor.anchor = null; selecting = false; scrollbarDrag = null;
        selectedRow = -1;
        cursor.caret = new Point(0, 0);
    }

    void clearSelection() {
        resetSelection();
        applyProgress();
        cursor.caret = new Point(Math.min(Math.max(0, first), Math.max(0, total() - 1)), 0);
    }

    void selectAll() {
        if (total() == 0) { clearSelection(); return; }
        pause(); stopSearchReveal();
        int start = headCount() > 0 ? 0 : available.tailFirst();
        cursor.anchor = new Point(start, 0); cursor.caret = new Point(total() - 1, Integer.MAX_VALUE);
    }
    private int headCount() { return available.headCount(); }
    private int tailCount() { return available.tailCount(); }
    private int total() { return available.count(); }
    private int height() { return frame == null ? 1 : Math.max(1, frame.body().height()); }
    private int maximum() { return Math.max(0, total() - height()); }

    Anchor anchor() {
        return first >= available.tailFirst() && tailCount() > 0 ? new Anchor(true, first - total())
            : new Anchor(false, Math.min(first, Math.max(0, headCount() - 1)));
    }

    String status() {
        String limitation = cursor.cache.failure() == null ? "" : UiSymbols.drawing(" · ошибка подготовки страницы");
        if (displayedLive != null && (displayedLive.trailingPartial()
            || available.tailCount() > 0 && available.tailSkip == 0 && displayedLive.leadingPartial()))
            limitation += UiSymbols.drawing(" · неполная строка");
        if (log) return UiSymbols.drawing("Лог · ") + (following ? "слежение" : "пауза")
            + (latestLive != displayedLive ? UiSymbols.drawing(" · новые данные") : "")
            + UiSymbols.drawing(" · доступно: ") + (headCount() + tailCount()) + " строк" + limitation;
        return UiSymbols.drawing("Предпросмотр · ") + (available.isTail(first) ? "конец" : "начало")
            + UiSymbols.drawing(" · только чтение · ") + available.encoding
            + (preview != null && preview.provisionalEncoding() ? "?" : "") + limitation;
    }

    static final String CANCEL_LABEL = "[Cancel]";

    static String progress(StorageOperation.Progress progress, boolean preview, boolean log, int width) {
        String amount = progress.totalBytes() < 0 ? size(progress.completedBytes())
            : pair(progress.completedBytes(), progress.totalBytes());
        String prefix = log ? "Лог · только чтение · " : "Подготовка файла: ";
        String base = UiSymbols.drawing(prefix) + amount + (preview ? UiSymbols.drawing(" · предпросмотр") : "")
            + UiSymbols.drawing(" · Esc — отмена");
        String cancel = " " + CANCEL_LABEL;
        if (width < CellText.width(cancel)) return NotificationPresentation.fit(UiSymbols.drawing("Esc — отмена"), width);
        String both = " " + LogTailView.DISABLE_LABEL + cancel;
        String actions = log && width >= CellText.width(both) ? both : cancel;
        int available = width - CellText.width(actions);
        return CellText.fit(NotificationPresentation.fit(base, available), available) + actions;
    }

    private static String size(long bytes) {
        long unit = bytes >= (1L << 30) ? 1L << 30 : 1L << 20;
        return String.format(Locale.ROOT, "%.1f", (double) bytes / unit).replace('.', ',')
            + (unit == (1L << 30) ? " ГиБ" : " МиБ");
    }

    private static String pair(long completed, long total) {
        long unit = total >= (1L << 30) ? 1L << 30 : 1L << 20;
        return String.format(Locale.ROOT, "%.1f / %.1f", (double) completed / unit, (double) total / unit)
            .replace('.', ',') + (unit == (1L << 30) ? " ГиБ" : " МиБ");
    }

    Frame prepare(Rect bounds) {
        Rect scrollbar = bounds.width() < 2 ? new Rect(0, 0, 0, 0)
            : new Rect(bounds.rightExclusive() - 1, bounds.y(), 1, bounds.height());
        Rect body = new Rect(bounds.x(), bounds.y(), Math.max(0, bounds.width() - scrollbar.width()), bounds.height());
        int maximumFirst = Math.max(0, total() - Math.max(1, body.height()));
        if (atPageTarget()) first = pageTarget.row();
        else if (requestedBottom >= 0) {
            first = requestedBottom - body.height() + 1;
            requestedBottom = -1;
        }
        first = following ? maximumFirst : Math.max(0, Math.min(first, maximumFirst));
        // A tab switch can reveal a hit before the Find bar reduces the new frame's height.
        if (allowSearchReveal && selectedRow >= 0 && body.height() != height()
                && (selectedRow < first || selectedRow - first >= body.height()))
            first = Math.min(selectedRow, maximumFirst);
        int digits = pageFirstLine > 0 ? Long.toString(pageFirstLine + headCount() - 1).length()
            : Integer.toString(Math.max(headCount(), tailCount())).length() + (pageFirstLine == 0 ? 1 : 0);
        int contentWidth = Math.max(0, body.width() - Math.min(body.width(), digits + 3));
        int horizon = highlightMatcher == null ? 0 : highlightMatcher.prefixLookAheadUtf16();
        boolean fullHighlight = horizon < 0;
        int lookAhead = Math.max(0, horizon);
        cursor.prepare(available, first, Math.max(1, body.height()), contentWidth, fullHighlight, lookAhead);
        var rows = new java.util.ArrayList<DisplayRow>();
        var visibleDecorations = new java.util.HashSet<DecorationKey>();
        pendingSearchWork = false; highlightLimited = false;
        for (int row = first; row < Math.min(total(), first + body.height()); row++) {
            CharSequence text = available.isGap(row) ? null : cursor.cache.line(available, row);
            var geometry = text == null ? null : cursor.cache.geometry(available, row, cursor.left, contentWidth);
            if (geometry == null) text = null;
            LogTailView.VisibleLine visible = new LogTailView.VisibleLine(List.of(), -1);
            List<dev.tuink.core.SearchMatcher.Match> matches = List.of();
            if (text != null) {
                var key = new DecorationKey(available.source(row).contentIdentity(), available.sourceLine(row));
                visibleDecorations.add(key);
                var value = decorations.get(key);
                if (value == null || value.text != text) {
                    while (decorations.size() >= 64) { var it = decorations.entrySet().iterator(); it.next(); it.remove(); }
                    value = new Decoration(text, highlightMatcher); decorations.put(key, value);
                }
                visible = geometry.visible(cursor.left, contentWidth);
                if (value.scanner != null && !visible.glyphs().isEmpty()) {
                    int from = visible.glyphs().getFirst().from(), to = visible.glyphs().getLast().to();
                    if (cursor.cache.highlightSafe(available, row, to, lookAhead, fullHighlight)) {
                        try { matches = value.scanner.findIntersecting(text, from, to, 8192,
                            dev.tuink.core.SearchOperationContext.bounded(200_000)); }
                        catch (dev.tuink.core.SearchException refused) { matches = List.of(); }
                        pendingSearchWork |= value.scanner.pending();
                        highlightLimited |= value.scanner.refused();
                    } else pendingSearchWork = true;
                }
                if (!cursor.cache.endKnown(available, row)) visible = new LogTailView.VisibleLine(visible.glyphs(), -1);
            }
            rows.add(new DisplayRow(row, text, visible, matches, row == selectedRow ? selectedStart : -1,
                row == selectedRow ? selectedEnd : -1, text != null && !cursor.cache.endKnown(available, row)));
        }
        // Decoration scanners retain their source sequence. Keep only this
        // viewport, so paging cannot pin a second cache of old long lines.
        decorations.keySet().retainAll(visibleDecorations);
        Scrollbar bar = RangeScrollbar.bar(scrollbar.isEmpty() ? new Rect(bounds.x(), bounds.y(), 1, 0) : scrollbar,
            first, headCount(), tailCount(), body.height(), available);
        int thumb = scrollbar.isEmpty() ? bounds.y() : scrollbar.y() + bar.thumbOffset();
        return frame = new Frame(preview, body, scrollbar, first, cursor.left, thumb, bar,
            Math.min(body.width(), digits + 3), available, List.copyOf(rows), cursor.anchor == null ? null : selection(),
            log && (available.generation == blockedGeneration || displayedLive != null && latestLive != null
                && displayedLive.generation() < latestLive.generation()), pageFirstLine);
    }

    private static int fraction(int value, int maximum, int extent) {
        return (int) Math.min(extent, Math.max(0, (long) value * extent / maximum));
    }

    boolean navigate(TuinkCommand command) {
        if (command == null) return false;
        if (command == TuinkCommand.EDIT_SELECT_ALL) { selectAll(); return true; }
        switch (command) {
            case CURSOR_SELECT_UP, CURSOR_SELECT_DOWN, CURSOR_SELECT_LEFT, CURSOR_SELECT_RIGHT,
                CURSOR_SELECT_HOME, CURSOR_SELECT_END, CURSOR_SELECT_DOCUMENT_START, CURSOR_SELECT_DOCUMENT_END -> {
                if (!cursor.acceptsInput()) return false;
                extendSelection(command); return true;
            }
            default -> { }
        }
        if (log && command == TuinkCommand.CURSOR_DOCUMENT_END) { resumeFollowing(); return true; }
        switch (command) {
            case CURSOR_UP -> scrollTo(first - 1);
            case CURSOR_DOWN -> scrollTo(first + 1);
            case CURSOR_PAGE_UP -> scrollTo(first - height());
            case CURSOR_PAGE_DOWN -> scrollTo(first + height());
            case CURSOR_DOCUMENT_START -> {
                displayedLive = latestLive;
                refreshBase();
                returnToBase();
                scrollTo(0); cursor.left = 0;
            }
            case CURSOR_DOCUMENT_END -> {
                returnToBase();
                moveToEnd();
            }
            case CURSOR_HOME -> cursor.left = 0;
            case CURSOR_END -> {
                cancelSeek();
                if (total() > 0) cursor.requestSeek(PreviewCursor.dataRow(available, first, true), Integer.MAX_VALUE);
            }
            case CURSOR_LEFT, CURSOR_WORD_LEFT -> cursor.left = Math.max(0, cursor.left - 4);
            case CURSOR_RIGHT, CURSOR_WORD_RIGHT -> cursor.left = Math.min(256 * 1024, cursor.left + 4);
            default -> { return false; }
        }
        following = false;
        if (command != TuinkCommand.CURSOR_END) stopSearchReveal();
        return true;
    }

    private int contentWidth() { return frame == null ? 1 : Math.max(1, frame.body().width() - frame.gutterWidth()); }

    private void extendSelection(TuinkCommand command) {
        if (total() == 0) return;
        if (!cursor.pending()) {
            pause(); allowSearchReveal = false;
            prepareSelectionOrigin();
        }
        cursor.extend(available, contentWidth(), command, this::revealCaret);
    }

    private void prepareSelectionOrigin() {
        if (cursor.anchor == null) {
            var match = selection();
            if (match != null) {
                cursor.anchor = new Point(match.firstRow(), match.firstOffset());
                cursor.caret = new Point(match.lastRow(), match.lastOffset());
                return;
            }
            if (atPageTarget()) {
                cursor.caret = pageTarget;
                return;
            }
        }
        // Scrolling can hide either end of the document. Only an existing range pins a hidden caret.
        int row = cursor.caret.row();
        if ((row < first || row - first >= height()) && cursor.selection(available) == null) {
            cursor.anchor = null;
            cursor.caret = new Point(PreviewCursor.dataRow(available, first, true), 0);
        }
    }

    private void revealCaret(int at) {
        if (at < first) scrollTo(at);
        else if (at >= first + height()) scrollTo(at - height() + 1);
    }

    private Point point(PointerEvent event) {
        if (total() == 0 || frame.body().height() == 0) return null;
        int row = Math.max(frame.first(), Math.min(frame.first() + frame.body().height() - 1,
            frame.first() + event.row() - frame.body().y()));
        row = PreviewCursor.dataRow(available, Math.min(total() - 1, row), row >= cursor.caret.row());
        var geometry = cursor.cache.geometry(available, row, cursor.left, contentWidth());
        if (geometry == null) { cursor.cache.prepare(available, row, 1, cursor.left, contentWidth(), -1, -1); return null; }
        int column = Math.max(0, event.column() - frame.body().x() - frame.gutterWidth()) + cursor.left;
        return new Point(row, geometry.offsetForVisualColumn(column, TerminalText.Bias.NEAREST));
    }

    /** True only for viewport input; chrome and other panes retain their normal routing. */
    boolean pointer(PointerEvent event) {
        if (frame == null) return false;
        if (event.kind() == PointerEvent.Kind.RELEASE && dragging()) {
            if (selecting) { Point next = point(event); if (next != null) cursor.caret = next; }
            cancelDrag(); return true;
        }
        var point = new dev.tuiframe.geometry.Point(event.column(), event.row());
        if (Scrollbar.captures(event, scrollbarDrag)) {
            scrollTo(frame.bar().drag(point, scrollbarDrag));
            following = false; stopSearchReveal();
            return true;
        }
        if (event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT) {
            var press = frame.bar().press(point);
            if (press.isPresent()) {
                scrollTo(press.get().offset()); scrollbarDrag = press.get().drag();
                following = false; stopSearchReveal();
                return true;
            }
        }
        if (selecting && (event.kind() == PointerEvent.Kind.DRAG || event.kind() == PointerEvent.Kind.MOVE)) {
            Point next = point(event); if (next != null) cursor.caret = next;
            return true;
        }
        if (!frame.body().contains(event.column(), event.row())) return false;
        if (event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT) {
            boolean extend = event.modifiers().contains(KeyStroke.Modifier.SHIFT) && cursor.anchor != null;
            Point next = point(event);
            if (next != null) {
                // Defer adoption until release: next was resolved against this exact frame.
                stopSearchReveal();
                if (!extend) cursor.anchor = next;
                cursor.caret = next; selecting = true; following = false;
            }
            return true;
        }
        switch (event.kind()) {
            case SCROLL_DOWN -> scrollTo(first + 3);
            case SCROLL_UP -> scrollTo(first - 3);
            case SCROLL_LEFT -> cursor.left = Math.max(0, cursor.left - 4);
            case SCROLL_RIGHT -> cursor.left = Math.min(256 * 1024, cursor.left + 4);
            default -> { return false; }
        }
        following = false; stopSearchReveal();
        return true;
    }

    static void paint(Canvas canvas, Frame frame, UiStyles.Palette palette, boolean color) {
        CellStyle body = color ? palette.windows().renderBody() : CellStyle.DEFAULT;
        CellStyle gutter = color ? palette.windows().renderGutter() : CellStyle.DEFAULT;
        CellStyle warning = color ? palette.windows().notifyWarning() : CellStyle.DEFAULT;
        canvas.fill(frame.body(), body);
        if (frame.preview() == null && frame.available().count() == 0) {
            CellText.drawClipped(canvas, frame.body().x(), frame.body().y(), UiSymbols.drawing("Подготовка предпросмотра…"), body, frame.body().width());
        } else {
            for (DisplayRow row : frame.rows()) {
                int y = frame.body().y() + row.index() - frame.first();
                if (frame.available().isGap(row.index())) {
                    CellText.drawClipped(canvas, frame.body().x(), y,
                        frame.historyBlocked() ? UiSymbols.drawing("… часть истории недоступна …")
                        : frame.preview() != null && (frame.preview().headTruncated() || frame.preview().tailTruncated())
                            ? UiSymbols.drawing("… фрагменты ограничены; середина подготавливается …")
                            : UiSymbols.drawing("… середина файла подготавливается …"), warning, frame.body().width());
                    continue;
                }
                String number = frame.pageFirstLine() > 0 ? Long.toString(frame.pageFirstLine() + row.index())
                    : (frame.pageFirstLine() == 0 ? "+" : "") + frame.available().number(row.index());
                String label = " ".repeat(Math.max(0, frame.gutterWidth() - number.length() - 1)) + number + " ";
                CellText.drawClipped(canvas, frame.body().x(), y, label, gutter, frame.gutterWidth());
                int width = Math.max(0, frame.body().width() - frame.gutterWidth());
                if (row.text() == null) {
                    CellText.drawClipped(canvas, frame.body().x() + frame.gutterWidth(), y,
                        UiSymbols.drawing("… подготовка страницы …"), body, width);
                } else for (var glyph : row.visible().glyphs()) {
                    CellStyle style = body;
                    for (var match : row.matches()) if (match.startUtf16() < glyph.to() && match.endUtf16() > glyph.from()) {
                        style = color ? dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderSearchMatch())
                            : body.inverted(); break;
                    }
                    if (row.currentStart() >= 0 && row.currentStart() < glyph.to() && row.currentEnd() > glyph.from())
                        style = color ? dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderCurrentSearchMatch())
                            : body.inverted();
                    var selection = frame.selection();
                    if (selection != null && row.index() >= selection.firstRow() && row.index() <= selection.lastRow()) {
                        int from = row.index() == selection.firstRow() ? selection.firstOffset() : 0;
                        int to = row.index() == selection.lastRow() ? selection.lastOffset() : Integer.MAX_VALUE;
                        if (from < glyph.to() && to > glyph.from()) style = color
                            ? dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderSelection()) : body.inverted();
                    }
                    int x = frame.body().x() + frame.gutterWidth();
                    if (glyph.tab()) {
                        for (int at = Math.max(frame.left(), glyph.column()); at < Math.min(frame.left() + width,
                            glyph.column() + glyph.width()); at++) canvas.put(x + at - frame.left(), y, " ", style);
                    } else if (glyph.column() >= frame.left() && glyph.column() + glyph.width() <= frame.left() + width)
                        canvas.put(x + glyph.column() - frame.left(), y, glyph.display(), style);
                }
                int endColumn = row.visible().endColumn() - frame.left();
                if (row.clipped() && endColumn >= 0 && endColumn < width)
                    canvas.put(frame.body().x() + frame.gutterWidth() + endColumn, y, UiSymbols.cell('›'), warning);
                var selection = frame.selection();
                if (selection != null && row.index() >= selection.firstRow() && row.index() < selection.lastRow()
                    && row.visible().endColumn() >= 0 && endColumn >= 0 && endColumn < width)
                    canvas.put(frame.body().x() + frame.gutterWidth() + endColumn, y, " ", color
                        ? dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderSelection()) : body.inverted());
            }
        }
        if (!frame.scrollbar().isEmpty()) {
            canvas.fill(frame.scrollbar(), gutter);
            frame.bar().draw(canvas, new ScrollStyle(gutter, gutter));
            for (int at = 0; at < frame.scrollbar().height(); at++)
                if (frame.available().gap && at != frame.bar().thumbOffset()
                    && RangeScrollbar.unavailable(at, frame.scrollbar().height(), frame.available()))
                    canvas.put(frame.scrollbar().x(), frame.scrollbar().y() + at, UiSymbols.cell('▒'), gutter);
        }
    }
    @Override public void close() {
        resetSelection(); cursor.cache.close(); pausedPrefix.close(); decorations.clear(); preview = null; ready = null;
        latestLive = displayedLive = null; projection = Projection.BASE;
        available = AvailableText.capture(null, null, null); searchable = available; content = null;
        baseAvailable = available;
        frame = null;
    }
}
