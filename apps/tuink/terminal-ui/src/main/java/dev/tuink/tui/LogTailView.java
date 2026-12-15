package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.scroll.Scrollbar;
import dev.tuiframe.scroll.ScrollStyle;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.text.TerminalText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.render.EditorStyleAdapter;
import dev.tuink.tui.style.UiStyles;
import dev.tuink.tui.ui.NotificationPresentation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Owner-thread view of bounded immutable log windows; it never reads or edits a file. */
final class LogTailView {
    private static final Rect EMPTY = new Rect(0, 0, 0, 0);
    private static final int TAB_WIDTH = 4;
    private static final int MAX_LEFT = 16 * 1024 * 1024;
    static final String DISABLE_LABEL = "[Disable log]";
    private static final String DISABLE = " " + DISABLE_LABEL;

    record Glyph(int from, int to, int column, int width, boolean tab, String display) {}
    record VisibleLine(List<Glyph> glyphs, int endColumn) {
        VisibleLine { glyphs = List.copyOf(glyphs); }
    }
    record Row(int line, String text, VisibleLine visible) {}
    record Frame(LogFrame snapshot, Rect body, Rect scrollbar, Rect disable, Rect content,
                 int first, int left, int thumbRow, Scrollbar bar, int gutterWidth, List<Row> rows,
                 TextPosition selectionStart, TextPosition selectionEnd, boolean searchSelection) {
        Frame { rows = List.copyOf(rows); }
    }
    private record Match(int line, int from, int to) {}

    private LogFrame latest;
    private LogFrame displayed;
    private boolean following = true;
    private boolean selecting;
    private Scrollbar.Drag scrollbarDrag;
    private int first;
    private int left;
    private Frame frame;
    private TextPosition caret = new TextPosition(0, 0);
    private TextPosition anchor;
    private boolean searchSelection;
    private String query = "";
    private int[] needle = new int[0];
    private int[] failure = new int[0];
    private boolean caseSensitive;
    private Match match;
    private final Map<Integer, LineGeometry> geometry = new LinkedHashMap<>(16, .75f, true);

    boolean adopt(LogFrame next) {
        Objects.requireNonNull(next, "snapshot");
        if (latest != null && (next.generation() < latest.generation()
            || next.generation() == latest.generation() && next.sequence() <= latest.sequence())) return false;
        latest = next;
        if (following || displayed == null) display(next);
        return true;
    }

    LogFrame snapshot() { return displayed; }
    LogFrame latest() { return latest; }
    boolean following() { return following; }
    boolean atStart() { return first == 0; }
    boolean dragging() { return selecting || scrollbarDrag != null; }
    void cancelDrag() { selecting = false; scrollbarDrag = null; }
    void pause() { following = false; }

    void resumeFollowing() {
        following = true;
        clearSelection();
        cancelDrag();
        left = 0;
        if (latest != null) display(latest);
    }

    private void display(LogFrame next) {
        if (displayed != next) {
            displayed = next;
            geometry.clear();
        }
        first = maximum();
        caret = end();
    }

    private int count() { return displayed == null ? 0 : displayed.lines().size(); }
    private int height() { return frame == null ? 1 : Math.max(1, frame.body().height()); }
    private int maximum() { return Math.max(0, count() - height()); }
    private String line(int index) { return displayed.lines().get(index); }
    private TextPosition end() {
        return count() == 0 ? new TextPosition(0, 0)
            : new TextPosition(count() - 1, line(count() - 1).length());
    }

    private LineGeometry metrics(int index) {
        LineGeometry value = geometry.get(index);
        if (value != null) return value;
        value = new LineGeometry(line(index));
        while (geometry.size() >= 64) {
            var oldest = geometry.entrySet().iterator();
            oldest.next();
            oldest.remove();
        }
        geometry.put(index, value);
        return value;
    }

    String status() {
        String state = following ? "слежение" : "пауза";
        String pending = latest != displayed ? UiSymbols.drawing(" · новые данные") : "";
        String partial = displayed != null && (displayed.leadingPartial() || displayed.trailingPartial())
            ? UiSymbols.drawing(" · неполная строка") : "";
        String catchingUp = latest != null && latest.moreAvailable() ? UiSymbols.drawing(" · догружается") : "";
        return UiSymbols.drawing("Лог · ") + state + UiSymbols.drawing(" · окно: ") + count() + " строк" + partial + pending + catchingUp;
    }

    static String warning(int width) { return warning("", width); }
    static String warning(String progressSuffix, int width) {
        String base = UiSymbols.drawing("Лог: только чтение · Вид → Лог — отключить");
        if (progressSuffix != null && !progressSuffix.isBlank())
            base = UiSymbols.drawing("Лог: только чтение · Вид → Лог · ") + progressSuffix;
        int buttonWidth = CellText.width(DISABLE);
        if (width < buttonWidth) return NotificationPresentation.fit("Лог: только чтение", Math.max(0, width));
        int available = width - buttonWidth;
        return CellText.fit(NotificationPresentation.fit(base, available), available) + DISABLE;
    }

    Frame prepare(Rect bounds, Rect notification, boolean showDisable) {
        Rect scrollbar = bounds.width() < 2 || bounds.height() == 0 ? EMPTY
            : new Rect(bounds.rightExclusive() - 1, bounds.y(), 1, bounds.height());
        Rect body = new Rect(bounds.x(), bounds.y(), Math.max(0, bounds.width() - scrollbar.width()), bounds.height());
        int visibleHeight = Math.max(1, body.height());
        int maximum = Math.max(0, count() - visibleHeight);
        first = following ? maximum : Math.max(0, Math.min(first, maximum));
        int gutterWidth = Math.min(body.width(), Integer.toString(Math.max(1, count())).length() + 3);
        Rect content = new Rect(body.x() + gutterWidth, body.y(), body.width() - gutterWidth, body.height());
        Scrollbar bar = Scrollbar.vertical(scrollbar.isEmpty() ? new Rect(bounds.x(), bounds.y(), 1, 0) : scrollbar, count(), first);
        int thumb = scrollbar.isEmpty() ? bounds.y() : scrollbar.y() + bar.thumbOffset();
        Rect disable = showDisable && notification.width() >= CellText.width(DISABLE) && notification.height() > 0
            ? new Rect(notification.rightExclusive() - CellText.width(DISABLE) + 1,
                notification.y(), CellText.width(DISABLE) - 1, notification.height()) : EMPTY;
        List<Row> rows = new ArrayList<>();
        for (int i = first; i < count() && i - first < body.height(); i++)
            rows.add(new Row(i, line(i), metrics(i).visible(left, content.width())));
        TextPosition start = selectionStart(), finish = selectionEnd();
        frame = new Frame(displayed, body, scrollbar, disable, content, first, left, thumb, bar,
            gutterWidth, rows, start, finish, searchSelection);
        return frame;
    }

    boolean navigate(TuinkCommand command) {
        if (command == null) return false;
        if (command == TuinkCommand.CURSOR_DOCUMENT_END) { resumeFollowing(); return true; }
        if (command == TuinkCommand.EDIT_SELECT_ALL) { selectAll(); return true; }
        if (command == TuinkCommand.SEARCH_NEXT) { findNext(false); return true; }
        if (command == TuinkCommand.SEARCH_PREVIOUS) { findNext(true); return true; }
        switch (command) {
            case CURSOR_SELECT_UP, CURSOR_SELECT_DOWN, CURSOR_SELECT_LEFT, CURSOR_SELECT_RIGHT,
                CURSOR_SELECT_HOME, CURSOR_SELECT_END, CURSOR_SELECT_DOCUMENT_START, CURSOR_SELECT_DOCUMENT_END -> {
                extendSelection(command);
                return true;
            }
            case CURSOR_UP -> first--;
            case CURSOR_DOWN -> first++;
            case CURSOR_PAGE_UP -> first -= height();
            case CURSOR_PAGE_DOWN -> first += height();
            case CURSOR_DOCUMENT_START -> {
                clearSelection();
                cancelDrag();
                first = 0;
                left = 0;
                caret = new TextPosition(0, 0);
            }
            case CURSOR_HOME -> left = 0;
            case CURSOR_END -> {
                if (count() > 0) left = Math.max(0, metrics(Math.min(count() - 1, first)).visualWidth() - contentWidth());
            }
            case CURSOR_LEFT, CURSOR_WORD_LEFT -> left = Math.max(0, left - 4);
            case CURSOR_RIGHT, CURSOR_WORD_RIGHT -> left = Math.min(MAX_LEFT, left + 4);
            default -> { return false; }
        }
        pause();
        first = Math.max(0, Math.min(first, maximum()));
        return true;
    }

    private void extendSelection(TuinkCommand command) {
        pause();
        if (count() == 0) return;
        if (anchor == null) anchor = caret;
        searchSelection = false;
        int at = Math.min(count() - 1, caret.line()), offset = caret.utf16Offset();
        LineGeometry current = metrics(at);
        switch (command) {
            case CURSOR_SELECT_LEFT -> {
                if (offset > 0) offset = current.previousBoundary(offset);
                else if (at > 0) offset = line(--at).length();
            }
            case CURSOR_SELECT_RIGHT -> {
                if (offset < line(at).length()) offset = current.nextBoundary(offset);
                else if (at + 1 < count()) { at++; offset = 0; }
            }
            case CURSOR_SELECT_UP, CURSOR_SELECT_DOWN -> {
                int column = current.visualColumnAt(offset);
                at = Math.max(0, Math.min(count() - 1, at + (command == TuinkCommand.CURSOR_SELECT_UP ? -1 : 1)));
                offset = metrics(at).offsetForVisualColumn(column, TerminalText.Bias.NEAREST);
            }
            case CURSOR_SELECT_HOME -> offset = 0;
            case CURSOR_SELECT_END -> offset = line(at).length();
            case CURSOR_SELECT_DOCUMENT_START -> { at = 0; offset = 0; }
            case CURSOR_SELECT_DOCUMENT_END -> { at = count() - 1; offset = line(at).length(); }
            default -> { }
        }
        caret = new TextPosition(at, offset);
        reveal(caret);
    }

    private int contentWidth() { return frame == null ? 1 : Math.max(1, frame.content().width()); }
    private void reveal(TextPosition position) {
        if (position.line() < first) first = position.line();
        else if (position.line() >= first + height()) first = position.line() - height() + 1;
        int column = metrics(position.line()).visualColumnAt(position.utf16Offset());
        if (column < left) left = column;
        else if (column >= left + contentWidth()) left = column - contentWidth() + 1;
        first = Math.max(0, Math.min(first, maximum()));
    }

    boolean pointer(PointerEvent event) {
        if (frame == null) return false;
        if (event.kind() == PointerEvent.Kind.RELEASE && dragging()) { cancelDrag(); return true; }
        Point point = new Point(event.column(), event.row());
        if (Scrollbar.captures(event, scrollbarDrag)) {
            first = frame.bar().drag(point, scrollbarDrag);
            return true;
        }
        if (event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT) {
            var press = frame.bar().press(point);
            if (press.isPresent()) {
                pause();
                first = press.get().offset();
                scrollbarDrag = press.get().drag();
                return true;
            }
        }
        if (selecting && (event.kind() == PointerEvent.Kind.DRAG || event.kind() == PointerEvent.Kind.MOVE)) {
            if (event.row() < frame.body().y()) first = Math.max(0, first - 1);
            else if (event.row() >= frame.body().bottomExclusive()) first = Math.min(maximum(), first + 1);
            caret = positionAt(event);
            return true;
        }
        if (!frame.body().contains(event.column(), event.row())) return false;
        switch (event.kind()) {
            case SCROLL_UP -> first -= 3;
            case SCROLL_DOWN -> first += 3;
            case SCROLL_LEFT -> left = Math.max(0, left - 4);
            case SCROLL_RIGHT -> left = Math.min(MAX_LEFT, left + 4);
            case PRESS -> {
                if (event.button() != PointerEvent.Button.LEFT || count() == 0) return true;
                TextPosition next = positionAt(event);
                if (!event.modifiers().contains(KeyStroke.Modifier.SHIFT) || anchor == null) anchor = next;
                caret = next;
                searchSelection = false;
                selecting = true;
            }
            default -> { return true; }
        }
        pause();
        first = Math.max(0, Math.min(first, maximum()));
        return true;
    }

    private TextPosition positionAt(PointerEvent event) {
        if (count() == 0) return new TextPosition(0, 0);
        int at = Math.max(0, Math.min(count() - 1, first
            + Math.max(0, Math.min(height() - 1, event.row() - frame.body().y()))));
        int column = left + Math.max(0, event.column() - frame.content().x());
        return new TextPosition(at, metrics(at).offsetForVisualColumn(column, TerminalText.Bias.NEAREST));
    }

    boolean disablePressed(PointerEvent event) {
        return frame != null && event.kind() == PointerEvent.Kind.PRESS && event.button() == PointerEvent.Button.LEFT
            && frame.disable().contains(event.column(), event.row());
    }

    void selectAll() {
        pause();
        anchor = new TextPosition(0, 0);
        caret = end();
        searchSelection = false;
    }

    void clearSelection() { anchor = null; searchSelection = false; match = null; }
    private TextPosition selectionStart() {
        return anchor == null || anchor.equals(caret) ? null : anchor.compareTo(caret) < 0 ? anchor : caret;
    }
    private TextPosition selectionEnd() {
        return anchor == null || anchor.equals(caret) ? null : anchor.compareTo(caret) < 0 ? caret : anchor;
    }

    String selectedText() {
        TextPosition start = selectionStart(), finish = selectionEnd();
        if (start == null || count() == 0) return "";
        StringBuilder result = new StringBuilder();
        for (int i = start.line(); i <= finish.line(); i++) {
            if (i > start.line()) result.append('\n');
            int from = i == start.line() ? start.utf16Offset() : 0;
            int to = i == finish.line() ? finish.utf16Offset() : line(i).length();
            result.append(line(i), from, to);
        }
        return result.toString();
    }

    /** Literal search of the pinned loaded window; no full-file search or editing model is involved. */
    boolean search(String text, boolean sensitive) {
        pause();
        query = Objects.requireNonNull(text, "query");
        caseSensitive = sensitive;
        needle = query.codePoints().map(cp -> fold(cp, sensitive)).toArray();
        failure = new int[needle.length];
        for (int i = 1, j = 0; i < needle.length; i++) {
            while (j > 0 && needle[i] != needle[j]) j = failure[j - 1];
            if (needle[i] == needle[j]) j++;
            failure[i] = j;
        }
        match = null;
        return locate(false, true);
    }

    boolean findNext(boolean backward) { pause(); return locate(backward, false); }

    private boolean locate(boolean backward, boolean fresh) {
        if (needle.length == 0 || count() == 0) { clearSelection(); return false; }
        int thresholdLine = fresh ? 0 : match == null ? caret.line() : match.line();
        int thresholdOffset = fresh ? -1 : match == null ? caret.utf16Offset() : match.from();
        int chosenLine = -1, chosenFrom = 0, chosenTo = 0;
        int wrappedLine = -1, wrappedFrom = 0, wrappedTo = 0;
        int[] starts = new int[needle.length];
        scan: for (int l = 0; l < count(); l++) {
            String value = line(l);
            for (int offset = 0, matched = 0, ordinal = 0; offset < value.length(); ordinal++) {
                int codePoint = value.codePointAt(offset);
                starts[ordinal % starts.length] = offset;
                offset += Character.charCount(codePoint);
                int folded = fold(codePoint, caseSensitive);
                while (matched > 0 && folded != needle[matched]) matched = failure[matched - 1];
                if (folded == needle[matched]) matched++;
                if (matched != needle.length) continue;
                int from = starts[(ordinal - needle.length + 1) % starts.length];
                int relation = l == thresholdLine ? Integer.compare(from, thresholdOffset) : Integer.compare(l, thresholdLine);
                if (wrappedLine < 0 || backward) { wrappedLine = l; wrappedFrom = from; wrappedTo = offset; }
                if (backward ? relation < 0 : relation > 0) {
                    chosenLine = l; chosenFrom = from; chosenTo = offset;
                    if (!backward) break scan;
                }
                matched = failure[matched - 1];
            }
        }
        if (chosenLine < 0) { chosenLine = wrappedLine; chosenFrom = wrappedFrom; chosenTo = wrappedTo; }
        if (chosenLine < 0) { clearSelection(); return false; }
        // Copy and pointer selections always include complete graphemes, even if a literal hit starts inside one.
        LineGeometry metric = metrics(chosenLine);
        anchor = new TextPosition(chosenLine, metric.floorBoundary(chosenFrom));
        caret = new TextPosition(chosenLine, metric.ceilBoundary(chosenTo));
        match = new Match(chosenLine, chosenFrom, chosenTo);
        searchSelection = true;
        reveal(caret);
        reveal(anchor);
        return true;
    }

    private static int fold(int codePoint, boolean sensitive) {
        return sensitive ? codePoint : Character.toLowerCase(Character.toUpperCase(codePoint));
    }

    static void paint(Canvas canvas, Frame frame, UiStyles.Palette palette, boolean color) {
        CellStyle body = color ? palette.windows().renderBody() : CellStyle.DEFAULT;
        CellStyle gutter = color ? palette.windows().renderGutter() : CellStyle.DEFAULT;
        CellStyle warning = color ? palette.windows().notifyWarning() : CellStyle.DEFAULT;
        CellStyle selected = color ? EditorStyleAdapter.toCell(frame.searchSelection()
            ? palette.windows().renderCurrentSearchMatch() : palette.windows().renderSelection()) : body.inverted();
        canvas.fill(frame.body(), body);
        if (frame.snapshot() == null && !frame.body().isEmpty()) CellText.drawClipped(canvas, frame.body().x(), frame.body().y(),
            UiSymbols.drawing("Подготовка хвоста лога…"), warning, frame.body().width());
        for (Row row : frame.rows()) {
            int y = frame.body().y() + row.line() - frame.first();
            String number = Integer.toString(row.line() - frame.snapshot().lines().size());
            String label = " ".repeat(Math.max(0, frame.gutterWidth() - number.length() - 1)) + number + " ";
            CellText.drawClipped(canvas, frame.body().x(), y, label, gutter, frame.gutterWidth());
            int width = frame.content().width();
            for (Glyph glyph : row.visible().glyphs()) paintGlyph(canvas, frame, glyph, y, body);
            paintSelection(canvas, frame, row, y, selected);
            if (frame.gutterWidth() > 0 && row.line() == 0 && frame.snapshot().leadingPartial())
                canvas.put(frame.body().x(), y, UiSymbols.cell('‹'), warning);
            if (width > 0 && row.line() + 1 == frame.snapshot().lines().size() && frame.snapshot().trailingPartial()) {
                int at = row.visible().endColumn() < 0 ? -1 : row.visible().endColumn() - frame.left();
                if (at >= 0 && at < width) canvas.put(frame.content().x() + at, y, UiSymbols.cell('›'), warning);
            }
        }
        if (!frame.scrollbar().isEmpty()) {
            canvas.fill(frame.scrollbar(), gutter);
            frame.bar().draw(canvas, new ScrollStyle(gutter, gutter));
        }
    }

    private static void paintSelection(Canvas canvas, Frame frame, Row row, int y, CellStyle selected) {
        TextPosition start = frame.selectionStart(), end = frame.selectionEnd();
        if (start == null || row.line() < start.line() || row.line() > end.line() || frame.content().width() == 0) return;
        int from = row.line() == start.line() ? start.utf16Offset() : 0;
        int to = row.line() == end.line() ? end.utf16Offset() : row.text().length();
        for (Glyph glyph : row.visible().glyphs())
            if (glyph.from() < to && glyph.to() > from) paintGlyph(canvas, frame, glyph, y, selected);
        if (row.line() < end.line()) {
            int column = row.visible().endColumn() < 0 ? -1 : row.visible().endColumn() - frame.left();
            if (column >= 0 && column < frame.content().width()) canvas.put(frame.content().x() + column, y, " ", selected);
        }
    }

    private static void paintGlyph(Canvas canvas, Frame frame, Glyph glyph, int y, CellStyle style) {
        int right = frame.left() + frame.content().width();
        if (glyph.tab()) {
            int first = Math.max(frame.left(), glyph.column()), last = Math.min(right, glyph.column() + glyph.width());
            for (int at = first; at < last; at++) canvas.put(frame.content().x() + at - frame.left(), y, " ", style);
        } else if (glyph.column() >= frame.left() && glyph.column() + glyph.width() <= right) {
            canvas.put(frame.content().x() + glyph.column() - frame.left(), y, glyph.display(), style);
        }
    }

    /**
     * Sparse source-coordinate checkpoints, extended only as far as a requested cell/offset.
     * Normal frames segment their visible slice and reuse it; no full-line metric arrays exist.
     */
    static final class LineGeometry {
        private static final int CHECKPOINT_UNITS = 4096;
        private record Point(int offset, int column) {}
        private record Location(int offset, int column, int previous, int next, int nextColumn) {}
        private final CharSequence text;
        private final int sourceOffset, sourceColumn;
        private final ArrayList<Point> points = new ArrayList<>();
        private int cachedLeft = -1, cachedWidth = -1;
        private VisibleLine cached;

        private Runnable workCheck = () -> {};
        private int preparedThrough;

        LineGeometry(CharSequence text) {
            this(text, 0, 0);
        }

        /** A complete grapheme suffix keeps the original source and tab-stop coordinates. */
        LineGeometry(CharSequence text, int sourceOffset, int sourceColumn) {
            String resident = text instanceof dev.tuink.editor.document.ImmutableText immutable
                ? immutable.cachedString() : null;
            this.text = resident == null ? text : resident;
            this.sourceOffset = sourceOffset; this.sourceColumn = sourceColumn;
            points.add(new Point(0, sourceColumn));
        }

        int sourceOffset() { return sourceOffset; }
        int sourceColumn() { return sourceColumn; }

        /** Capture on the UI owner, extend only the detached copy on its worker. */
        LineGeometry copy(Runnable check) {
            var copy = new LineGeometry(text, sourceOffset, sourceColumn);
            copy.points.clear(); copy.points.addAll(points);
            copy.preparedThrough = preparedThrough;
            copy.cachedLeft = cachedLeft; copy.cachedWidth = cachedWidth; copy.cached = cached;
            copy.workCheck = check;
            return copy;
        }
        void prepared() { workCheck = () -> {}; }
        boolean preparedOffset(int offset) {
            if (offset < sourceOffset || (long) offset > (long) sourceOffset + text.length()) return false;
            int safe = offset - sourceOffset;
            // location(boundary) inspects the following grapheme. A viewport
            // ending at this boundary has not prepared that next cell yet.
            return safe < preparedThrough || safe == text.length() && preparedThrough == text.length();
        }


        private Point checkpoint(int target, boolean byColumn) {
            int low = 0, high = points.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                Point point = points.get(middle);
                int value = byColumn ? point.column() : point.offset();
                if (value < target) low = middle + 1; else high = middle;
            }
            return points.get(Math.max(0, low - 1));
        }

        private void remember(int offset, int column) {
            preparedThrough = Math.max(preparedThrough, offset);
            Point last = points.get(points.size() - 1);
            if (offset > last.offset() && (offset - last.offset() >= CHECKPOINT_UNITS || offset == text.length()))
                points.add(new Point(offset, column));
        }

        private TerminalText.GraphemeCursor cursor(Point start) {
            return TerminalText.graphemeCursor(TerminalText.slice(text, start.offset(), text.length()));
        }

        private static int advance(TerminalText.GraphemeCursor cursor, int column) {
            return cursor.isTab() ? TAB_WIDTH - column % TAB_WIDTH : Math.max(1, cursor.width());
        }

        private Location location(int target) {
            int safe = (int) Math.max(0L, Math.min(text.length(), (long) target - sourceOffset));
            Point start = checkpoint(safe, false);
            var cursor = cursor(start);
            int column = start.column(), previous = start.offset();
            int checked = 0;
            while (cursor.advance()) {
                if ((checked++ & 1023) == 0) workCheck.run();
                int from = start.offset() + cursor.start(), to = start.offset() + cursor.end();
                int nextColumn = column + advance(cursor, column);
                remember(to, nextColumn);
                if (safe < to) return new Location(sourceOffset + from, column, sourceOffset + previous,
                    sourceOffset + to, nextColumn);
                previous = from;
                column = nextColumn;
            }
            return new Location(sourceOffset + text.length(), column, sourceOffset + previous,
                sourceOffset + text.length(), column);
        }

        int floorBoundary(int offset) { return location(offset).offset(); }
        int ceilBoundary(int offset) {
            Location at = location(offset);
            return at.offset() == offset ? at.offset() : at.next();
        }
        int previousBoundary(int offset) {
            Location at = location(offset);
            return at.offset() < offset ? at.offset() : at.previous();
        }
        int nextBoundary(int offset) { return location(offset).next(); }
        int visualColumnAt(int offset) { return location(offset).column(); }
        int visualWidth() { return location(sourceOffset + text.length()).column(); }

        int offsetForVisualColumn(int target, TerminalText.Bias bias) {
            int safe = Math.max(0, target);
            Point start = checkpoint(safe, true);
            var cursor = cursor(start);
            int column = start.column();
            int checked = 0;
            while (cursor.advance()) {
                if ((checked++ & 1023) == 0) workCheck.run();
                int from = start.offset() + cursor.start(), to = start.offset() + cursor.end();
                int nextColumn = column + advance(cursor, column);
                remember(to, nextColumn);
                if (safe == column) return sourceOffset + from;
                if (safe < nextColumn) return switch (bias) {
                    case FLOOR -> sourceOffset + from;
                    case CEIL -> sourceOffset + to;
                    case NEAREST -> sourceOffset + (safe - column <= nextColumn - safe ? from : to);
                };
                if (safe == nextColumn) return sourceOffset + to;
                column = nextColumn;
            }
            return sourceOffset + text.length();
        }

        VisibleLine visible(int left, int width) {
            if (left == cachedLeft && width == cachedWidth) return cached;
            List<Glyph> glyphs = new ArrayList<>();
            int endColumn = -1;
            if (width > 0) {
                Point start = checkpoint(left, true);
                var cursor = cursor(start);
                int column = start.column(), offset = start.offset();
                long right = (long) left + width;
                int checked = 0;
                while (column < right && cursor.advance()) {
                    if ((checked++ & 1023) == 0) workCheck.run();
                    int from = start.offset() + cursor.start(), to = start.offset() + cursor.end();
                    int cells = advance(cursor, column);
                    if ((long) column + cells > left) glyphs.add(new Glyph(sourceOffset + from, sourceOffset + to,
                        column, cells, cursor.isTab(),
                        cursor.isTab() ? "" : TerminalText.sanitizeGrapheme(text, from, to)));
                    column += cells;
                    offset = to;
                    remember(offset, column);
                }
                if (offset == text.length()) endColumn = column;
            }
            cachedLeft = left;
            cachedWidth = width;
            return cached = new VisibleLine(glyphs, endColumn);
        }
    }
}
