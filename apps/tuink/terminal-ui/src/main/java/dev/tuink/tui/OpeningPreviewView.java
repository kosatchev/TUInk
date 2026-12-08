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
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.tui.ui.NotificationPresentation;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.UUID;

/** Bounded read-only opening viewport. No editing model, storage handle or worker is retained here. */
final class OpeningPreviewView implements AutoCloseable {
    record Anchor(boolean tail, int offset) {
        int line(int count) { return Math.max(0, Math.min(count - 1, tail ? count + offset : offset)); }
    }

    record Frame(DocumentOpenPreview preview, Rect body, Rect scrollbar,
                 int first, int left, int thumbRow, Scrollbar bar, int gutterWidth, AvailableText available, List<DisplayRow> rows, Selection selection, boolean historyBlocked, long pageFirstLine) {}
    record DisplayRow(int index, CharSequence text, LogTailView.VisibleLine visible,
                      List<dev.tuink.core.SearchMatcher.Match> matches, int currentStart, int currentEnd, boolean clipped) {}
    /** Captured immutable range; read it only on a detached clipboard worker. */
    record Selection(AvailableText text, int firstRow, int firstOffset, int lastRow, int lastOffset) {
        Selection {
            Objects.requireNonNull(text, "text");
            if (firstRow < 0 || lastRow < firstRow || lastRow >= text.count()
                || firstOffset < 0 || lastOffset < 0 || firstRow == lastRow && firstOffset > lastOffset)
                throw new IllegalArgumentException("Invalid preview selection");
        }

        String selectedText(StorageOperation operation, int maximumCodeUnits) throws IOException {
            Objects.requireNonNull(operation, "operation").checkCancelled();
            if (maximumCodeUnits < 0) throw new IOException("Invalid clipboard size limit");
            if (text.gap && firstRow <= text.headCount() && lastRow >= text.headCount())
                throw new IOException("Selection crosses a file range which is still being prepared");
            StringBuilder result = new StringBuilder(Math.min(maximumCodeUnits, 4096));
            for (int row = firstRow; row <= lastRow; row++) {
                operation.checkCancelled();
                if (text.isGap(row)) throw new IOException("Selection includes an unavailable file range");
                var line = text.source(row).readLine(text.sourceLine(row), operation);
                int from = row == firstRow ? Math.min(firstOffset, line.length()) : 0;
                int to = row == lastRow ? Math.min(lastOffset, line.length()) : line.length();
                if (to < from) throw new IOException("Selection no longer matches its captured range");
                long addition = (long) to - from + (row == firstRow ? 0 : 1);
                if (addition > maximumCodeUnits - result.length())
                    throw new IOException("Selection exceeds the clipboard size limit");
                if (from != to && (from > 0 || to < line.length())) {
                    var cursor = TerminalText.graphemeCursor(line);
                    int checked = 0, floor = 0, ceil = line.length();
                    while (cursor.advance()) {
                        if ((checked++ & 1023) == 0) operation.checkCancelled();
                        if (cursor.end() <= from) floor = cursor.end();
                        else if (cursor.start() <= from) floor = cursor.start();
                        if (cursor.end() >= to) { ceil = cursor.end(); break; }
                    }
                    from = floor; to = ceil;
                    if ((long) to - from + (row == firstRow ? 0 : 1) > maximumCodeUnits - result.length())
                        throw new IOException("Selection exceeds the clipboard size limit");
                }
                if (row > firstRow) result.append('\n');
                result.append(line, from, to);
            }
            operation.checkCancelled();
            return result.toString();
        }
    }
    private record Point(int row, int offset) implements Comparable<Point> {
        @Override public int compareTo(Point other) {
            int line = Integer.compare(row, other.row);
            return line == 0 ? Integer.compare(offset, other.offset) : line;
        }
    }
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
        if (selectedRow >= 0) { reveal(selectedRow); requestSeek(selectedRow, selectedStart, null); }
    }
    void searchHighlight(String query, dev.tuink.editor.search.SearchOptions options, int row, int start, int end) {
        if (!highlightQuery.equals(query) || !highlightOptions.equals(options)) {
            highlightQuery = query; highlightOptions = options; decorations.clear();
            try { highlightMatcher = query.isEmpty() ? null : dev.tuink.core.SearchMatcher.compile(query, options); }
            catch (dev.tuink.core.SearchException refused) { highlightMatcher = null; }
        }
        if (row != selectedRow || start != selectedStart || end != selectedEnd) {
            selectedRow = row; selectedStart = start; selectedEnd = end;
            if (row >= 0 && allowSearchReveal) { reveal(row); requestSeek(row, start, null); }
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
    private AvailableText searchProjection;
    private AvailableText heldProjection;
    private final PausedLogPrefix pausedPrefix = new PausedLogPrefix();
    private boolean latestHistory;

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
        AvailableText desired = projected == null || projected.sameContent(baseAvailable) ? null : projected;
        if (desired == searchProjection && !(projected != null && heldProjection != null)) return;
        if (projected != null) heldProjection = null;
        Anchor before = anchor(); searchProjection = desired; refreshAvailable(); restore(before); selectedRow = -1;
    }
    /** Closing Find leaves the displayed immutable result in place until explicit Home/End navigation. */
    void finishSearch() {
        stopSearchReveal();
        if (searchProjection != null) heldProjection = available;
        searchProjection = null;
        selectedRow = -1;
    }
    private void refreshSearchable() {
        var next = AvailableText.capture(previewPending ? pendingPreview : preview,
            pendingReady == null ? ready : pendingReady, latestLive == null ? displayedLive : latestLive);
        if (!next.sameContent(searchable)) {
            searchable = next;
            content = null;
        }
    }

    private final PreviewReadCache cache = new PreviewReadCache();
    private long pageFirstLine = -1;
    // A seek near EOF can be below the first visible row, even more so after a resize.
    private int pageTargetRow = -1;
    private int requestedBottom = -1;

    boolean atEnd() { return first >= maximum(); }
    boolean atPageTarget() { return pageTargetRow >= 0; }

    void showPage(dev.tuink.editor.storage.log.LogByteAccess.Page page,
                  dev.tuink.editor.storage.log.LogFrame source, boolean backwards) {
        pageFirstLine = page.firstLine();
        long bytes = page.end() - page.start();
        adoptReady(new dev.tuink.editor.storage.DocumentReadyRange(
            dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(page.lines()), bytes, bytes,
            source.encodingName(), source.generation(), 1, true));
        reveal(page.row());
        if (backwards) requestedBottom = page.row();
        else pageTargetRow = page.row();
        if (page.column() > 0) requestSeek(page.row(), page.column(), null);
    }

    private boolean log;
    private long blockedGeneration = -1;
    void historyBlocked(long generation) { blockedGeneration = generation; }
    private boolean following;
    private int first;
    private int left;
    private Scrollbar.Drag scrollbarDrag;
    private boolean selecting;
    private Point caret = new Point(0, 0), anchor;
    private AvailableText selectionText;
    private DocumentOpenPreview pendingPreview;
    private boolean previewPending;
    private dev.tuink.editor.storage.DocumentReadyRange pendingReady;
    private Frame frame;
    private int seekRow = -1, seekOffset = -1;
    private TuinkCommand pendingSelectionCommand;

    private void requestSeek(int row, int offset, TuinkCommand after) {
        seekRow = row; seekOffset = offset; pendingSelectionCommand = after;
    }
    private boolean adoptSeek() {
        if (seekRow < 0) return false;
        int prepared = cache.suggestedLeft(available, seekRow, seekOffset);
        if (prepared < 0) return false;
        left = prepared;
        seekRow = -1; seekOffset = -1;
        TuinkCommand command = pendingSelectionCommand; pendingSelectionCommand = null;
        if (command != null) extendSelection(command);
        return true;
    }
    /** A clamped move can leave the exact byte target well below the top of the page. */
    private void scrollTo(int row) {
        int next = Math.max(0, Math.min(row, maximum()));
        if (next != first) pageTargetRow = -1;
        first = next;
    }

    private void stopSearchReveal() {
        allowSearchReveal = false; seekRow = -1; seekOffset = -1; pendingSelectionCommand = null;
    }
    private void followEnd() {
        first = maximum(); caret = new Point(Math.max(0, total() - 1), Integer.MAX_VALUE);
    }

    void wakeup(Runnable signal) { cache.wakeup(signal); pausedPrefix.wakeup(signal); }
    boolean collect() {
        boolean changed = cache.collect();
        if (pausedPrefix.collect()) {
            Anchor before = anchor(); refreshAvailable(); restore(before); changed = true;
        }
        return adoptSeek() || changed;
    }
    boolean busy() { return cache.busy() || pausedPrefix.busy(); }
    void logMode() { log = true; following = true; }
    boolean following() { return following; }
    AvailableText available() { return available; }
    int first() { return first; }
    void reveal(int row) {
        if (row != pageTargetRow) pageTargetRow = -1;
        following = false;
        first = Math.max(0, Math.min(row, maximum()));
    }
    void pause() { following = false; }
    void resumeFollowing() {
        clearSelection();
        cancelDrag();
        searchProjection = heldProjection = null;
        latestHistory = false; pausedPrefix.clear(); left = 0;
        following = true; displayedLive = latestLive;
        refreshAvailable(); followEnd();
    }

    boolean adopt(DocumentOpenPreview next) {
        if (preview == next) return false;
        if (dragging() || this.anchor != null) {
            pendingPreview = next; previewPending = true; refreshSearchable(); return true;
        }
        Anchor anchor = anchor(); boolean had = preview != null;
        preview = next; refreshAvailable();
        if (had) restore(anchor);
        if (following) followEnd();
        return true;
    }

    boolean adoptReady(dev.tuink.editor.storage.DocumentReadyRange next) {
        if (next == null || ready == next) return false;
        if (dragging() || selectionPinsRanges(next)) { pendingReady = next; refreshSearchable(); return true; }
        Anchor anchor = anchor();
        ready = next; refreshAvailable(); restore(anchor);
        if (following) followEnd();
        return true;
    }

    boolean adoptLive(dev.tuink.editor.storage.log.LogFrame next) {
        if (latestLive == next) return false;
        latestLive = next; refreshSearchable();
        if (!dragging() && (following || displayedLive == null)) { displayedLive = next; refreshAvailable(); followEnd(); }
        return true;
    }

    private void refreshAvailable() {
        refreshSearchable();
        boolean incompatiblePausedLog = log && !following && displayedLive != null && ready != null
            && (ready.generation() != displayedLive.generation()
                || AvailableText.incompatibleEncoding(ready.encodingName(), displayedLive.encodingName()));
        boolean frozenTail = log && !following && !latestHistory && displayedLive != null && ready != null
            && ready.generation() == displayedLive.generation() && ready.readyBytes() > displayedLive.endByteOffset();
        if (incompatiblePausedLog) {
            // Keep the paused prefix as well as its tail in the old immutable
            // snapshot. Explicit Home/End adopts the latest live identity.
            pausedPrefix.clear();
        } else if (frozenTail) {
            var capped = pausedPrefix.resolve(ready, displayedLive);
            // Retain the previous immutable range while the byte anchor is resolved (or cannot be resolved).
            if (capped != null) baseAvailable = AvailableText.capture(preview, capped, displayedLive);
        } else {
            pausedPrefix.clear();
            baseAvailable = AvailableText.capture(preview, ready, displayedLive);
        }
        available = searchProjection != null ? searchProjection : heldProjection != null ? heldProjection : baseAvailable;
    }
    private void restore(Anchor anchor) {
        first = anchor.tail() ? Math.max(0, available.count() + anchor.offset()) : anchor.offset();
    }
    DocumentOpenPreview preview() { return preview; }
    boolean dragging() { return scrollbarDrag != null || selecting; }
    void cancelDrag() { scrollbarDrag = null; selecting = false; applyDeferred(); }

    private boolean selectionPinsRanges(dev.tuink.editor.storage.DocumentReadyRange next) {
        if (anchor == null || selectionText == null) return false;
        return next.generation() != selectionText.generation || next.decoderRevision() != selectionText.decoderRevision
            || AvailableText.incompatibleEncoding(next.encodingName(), selectionText.encoding)
            || anchor.offset() == Integer.MAX_VALUE || caret.offset() == Integer.MAX_VALUE
            || selectionText.isTail(anchor.row()) || selectionText.isTail(caret.row());
    }

    private void applyDeferred() {
        if (dragging()) return;
        if (previewPending && anchor == null) {
            var next = pendingPreview; pendingPreview = null; previewPending = false; adopt(next);
        }
        if (pendingReady != null && !selectionPinsRanges(pendingReady)) {
            var next = pendingReady; pendingReady = null; adoptReady(next);
        }
    }

    Selection selection() {
        if (anchor != null && anchor.equals(caret)) return null;
        if (anchor == null) {
            if (selectedRow < 0 || selectedRow >= total() || available.isGap(selectedRow) || selectedStart < 0) return null;
            return new Selection(available, selectedRow, selectedStart, selectedRow, selectedEnd);
        }
        Point start = anchor.compareTo(caret) <= 0 ? anchor : caret;
        Point end = anchor.compareTo(caret) <= 0 ? caret : anchor;
        return new Selection(selectionText, start.row(), start.offset(), end.row(), end.offset());
    }

    void clearSelection() {
        anchor = null; selectionText = null; selecting = false;
        applyDeferred();
        caret = new Point(Math.min(Math.max(0, first), Math.max(0, total() - 1)), 0);
    }

    void selectAll() {
        if (total() == 0) { clearSelection(); return; }
        pause(); stopSearchReveal();
        selectionText = available;
        int start = headCount() > 0 ? 0 : available.tailFirst();
        anchor = new Point(start, 0); caret = new Point(total() - 1, Integer.MAX_VALUE);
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
        String limitation = cache.failure() == null ? "" : UiSymbols.drawing(" · ошибка подготовки страницы");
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
        if (atPageTarget()) first = pageTargetRow;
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
        adoptSeek();
        int contentWidth = Math.max(0, body.width() - Math.min(body.width(), digits + 3));
        int horizon = highlightMatcher == null ? 0 : highlightMatcher.prefixLookAheadUtf16();
        boolean fullHighlight = horizon < 0;
        int lookAhead = Math.max(0, horizon);
        cache.prepare(available, first, Math.max(1, body.height()), left, contentWidth, seekRow, seekOffset,
            fullHighlight, lookAhead);
        var rows = new java.util.ArrayList<DisplayRow>();
        var visibleDecorations = new java.util.HashSet<DecorationKey>();
        pendingSearchWork = false; highlightLimited = false;
        for (int row = first; row < Math.min(total(), first + body.height()); row++) {
            CharSequence text = available.isGap(row) ? null : cache.line(available, row);
            var geometry = text == null ? null : cache.geometry(available, row, left, contentWidth);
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
                visible = geometry.visible(left, contentWidth);
                if (value.scanner != null && !visible.glyphs().isEmpty()) {
                    int from = visible.glyphs().getFirst().from(), to = visible.glyphs().getLast().to();
                    if (cache.highlightSafe(available, row, to, lookAhead, fullHighlight)) {
                        try { matches = value.scanner.findIntersecting(text, from, to, 8192,
                            dev.tuink.core.SearchOperationContext.bounded(200_000)); }
                        catch (dev.tuink.core.SearchException refused) { matches = List.of(); }
                        pendingSearchWork |= value.scanner.pending();
                        highlightLimited |= value.scanner.refused();
                    } else pendingSearchWork = true;
                }
                if (!cache.endKnown(available, row)) visible = new LogTailView.VisibleLine(visible.glyphs(), -1);
            }
            rows.add(new DisplayRow(row, text, visible, matches, row == selectedRow ? selectedStart : -1,
                row == selectedRow ? selectedEnd : -1, text != null && !cache.endKnown(available, row)));
        }
        // Decoration scanners retain their source sequence. Keep only this
        // viewport, so paging cannot pin a second cache of old long lines.
        decorations.keySet().retainAll(visibleDecorations);
        Scrollbar bar = RangeScrollbar.bar(scrollbar.isEmpty() ? new Rect(bounds.x(), bounds.y(), 1, 0) : scrollbar,
            first, headCount(), tailCount(), body.height(), available);
        int thumb = scrollbar.isEmpty() ? bounds.y() : scrollbar.y() + bar.thumbOffset();
        return frame = new Frame(preview, body, scrollbar, first, left, thumb, bar,
            Math.min(body.width(), digits + 3), available, List.copyOf(rows), anchor == null ? null : selection(),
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
                searchProjection = heldProjection = null;
                latestHistory = true; pausedPrefix.clear(); displayedLive = latestLive;
                refreshAvailable(); scrollTo(0); left = 0;
            }
            case CURSOR_DOCUMENT_END -> {
                searchProjection = heldProjection = null; refreshAvailable(); scrollTo(maximum());
            }
            case CURSOR_HOME -> left = 0;
            case CURSOR_END -> {
                if (total() > 0) requestSeek(dataRow(first, true), Integer.MAX_VALUE, null);
            }
            case CURSOR_LEFT, CURSOR_WORD_LEFT -> left = Math.max(0, left - 4);
            case CURSOR_RIGHT, CURSOR_WORD_RIGHT -> left = Math.min(256 * 1024, left + 4);
            default -> { return false; }
        }
        following = false;
        if (command != TuinkCommand.CURSOR_END) stopSearchReveal();
        return true;
    }

    private int contentWidth() { return frame == null ? 1 : Math.max(1, frame.body().width() - frame.gutterWidth()); }

    private int dataRow(int row, boolean forward) {
        int result = Math.max(0, Math.min(row, total() - 1));
        if (available.isGap(result)) result += forward ? 1 : -1;
        return Math.max(0, Math.min(result, total() - 1));
    }

    private void extendSelection(TuinkCommand command) {
        if (total() == 0) return;
        pause(); stopSearchReveal();
        boolean starting = anchor == null;
        if (starting) {
            caret = new Point(dataRow(Math.max(first, caret.row()), true), caret.offset());
            selectionText = available; anchor = caret;
        } else if (selectionText != available) selectionText = available; // Head positions survive prefix growth.
        int at = dataRow(caret.row(), true), offset = caret.offset();
        CharSequence value = cache.line(available, at);
        var geometry = value == null ? null : cache.geometry(available, at, left, contentWidth());
        if (value == null || geometry == null || !cache.hasOffset(available, at, offset)
            || !geometry.preparedOffset(Math.min(offset, cache.sourceLength(available, at)))) {
            requestSeek(at, offset, command); return;
        }
        offset = Math.min(offset, cache.sourceLength(available, at));
        if (starting) anchor = new Point(at, offset);
        switch (command) {
            case CURSOR_SELECT_LEFT -> {
                if (offset > 0) offset = geometry.previousBoundary(offset);
                else if (at > 0) { at = dataRow(at - 1, false); offset = Integer.MAX_VALUE; }
            }
            case CURSOR_SELECT_RIGHT -> {
                if (offset < cache.sourceLength(available, at)) offset = geometry.nextBoundary(offset);
                else if (at + 1 < total()) { at = dataRow(at + 1, true); offset = 0; }
            }
            case CURSOR_SELECT_UP, CURSOR_SELECT_DOWN -> {
                int column = geometry.visualColumnAt(offset);
                at = dataRow(at + (command == TuinkCommand.CURSOR_SELECT_UP ? -1 : 1),
                    command == TuinkCommand.CURSOR_SELECT_DOWN);
                var target = cache.geometry(available, at, left, contentWidth());
                if (target == null) { cache.prepare(available, at, 1, left, contentWidth(), -1, -1); offset = 0; }
                else offset = target.offsetForVisualColumn(column, TerminalText.Bias.NEAREST);
            }
            case CURSOR_SELECT_HOME -> offset = 0;
            case CURSOR_SELECT_END -> offset = Integer.MAX_VALUE;
            case CURSOR_SELECT_DOCUMENT_START -> { at = dataRow(0, true); offset = 0; }
            case CURSOR_SELECT_DOCUMENT_END -> { at = total() - 1; offset = Integer.MAX_VALUE; }
            default -> { }
        }
        caret = new Point(at, offset);
        if (at < first) scrollTo(at);
        else if (at >= first + height()) scrollTo(at - height() + 1);
        var target = cache.geometry(available, at, left, contentWidth());
        CharSequence targetText = cache.line(available, at);
        if (target != null && targetText != null && cache.hasOffset(available, at, offset)
            && target.preparedOffset(Math.min(offset, cache.sourceLength(available, at)))) {
            int column = target.visualColumnAt(Math.min(offset, cache.sourceLength(available, at)));
            if (column < left) left = column;
            else if (column >= left + contentWidth()) left = Math.max(0, column - contentWidth() + 1);
        } else requestSeek(at, offset, null);
    }

    private Point point(PointerEvent event) {
        if (total() == 0 || frame.body().height() == 0) return null;
        int row = Math.max(frame.first(), Math.min(frame.first() + frame.body().height() - 1,
            frame.first() + event.row() - frame.body().y()));
        row = dataRow(Math.min(total() - 1, row), row >= caret.row());
        var geometry = cache.geometry(available, row, left, contentWidth());
        if (geometry == null) { cache.prepare(available, row, 1, left, contentWidth(), -1, -1); return null; }
        int column = Math.max(0, event.column() - frame.body().x() - frame.gutterWidth()) + left;
        return new Point(row, geometry.offsetForVisualColumn(column, TerminalText.Bias.NEAREST));
    }

    /** True only for viewport input; chrome and other panes retain their normal routing. */
    boolean pointer(PointerEvent event) {
        if (frame == null) return false;
        if (event.kind() == PointerEvent.Kind.RELEASE && dragging()) {
            if (selecting) { Point next = point(event); if (next != null) caret = next; }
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
            Point next = point(event); if (next != null) caret = next;
            return true;
        }
        if (!frame.body().contains(event.column(), event.row())) return false;
        if (event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT) {
            boolean extend = event.modifiers().contains(KeyStroke.Modifier.SHIFT) && anchor != null;
            Point next = point(event);
            if (next != null) {
                // Defer adoption until release: next was resolved against this exact frame.
                if (!extend) { anchor = next; selectionText = available; }
                else if (selectionText != available) selectionText = available;
                caret = next; selecting = true; following = false; stopSearchReveal();
            }
            return true;
        }
        switch (event.kind()) {
            case SCROLL_DOWN -> scrollTo(first + 3);
            case SCROLL_UP -> scrollTo(first - 3);
            case SCROLL_LEFT -> left = Math.max(0, left - 4);
            case SCROLL_RIGHT -> left = Math.min(256 * 1024, left + 4);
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
        cache.close(); pausedPrefix.close(); decorations.clear(); preview = pendingPreview = null; ready = pendingReady = null;
        latestLive = displayedLive = null; searchProjection = heldProjection = null;
        available = AvailableText.capture(null, null, null); searchable = available; content = null;
        baseAvailable = available;
        selectionText = null; anchor = null; frame = null;
    }
}
