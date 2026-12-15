package dev.tuink.tui;

import dev.tuiframe.text.TerminalText;
import dev.tuink.tui.command.TuinkCommand;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Selection and its reader normally advance with the viewport. An accepted copy can take ownership. */
final class PreviewCursor {
    record Point(int row, int offset) implements Comparable<Point> {
        @Override public int compareTo(Point other) {
            int line = Integer.compare(row, other.row);
            return line == 0 ? Integer.compare(offset, other.offset) : line;
        }
    }

    final PreviewReadCache cache;
    private final SelectionMoves moves = new SelectionMoves();
    Point caret = new Point(0, 0), anchor;
    int left;
    private int seekRow = -1, seekOffset = -1;
    private int preferredColumn = -1, pendingVerticalRow = -1;
    private Capture capture;

    PreviewCursor() { this(new PreviewReadCache()); }
    private PreviewCursor(PreviewReadCache cache) { this.cache = cache; }

    boolean pending() { return moves.pending(); }
    boolean acceptsInput() { return moves.acceptsInput(); }

    void requestSeek(int row, int offset) {
        seekRow = row; seekOffset = offset;
    }
    private void clearSeek() { seekRow = -1; seekOffset = -1; }

    void prepare(AvailableText text, int first, int count, int width, boolean full, int lookAhead) {
        adoptSeek(text, width);
        if (!pending()) cache.prepare(text, first, count, left, width, seekRow, seekOffset, full, lookAhead);
    }

    private boolean adoptSeek(AvailableText available, int width) {
        if (seekRow < 0) return false;
        int prepared = cache.suggestedLeft(available, seekRow, seekOffset, left, width);
        if (prepared < 0) return false;
        left = prepared;
        clearSeek();
        return true;
    }

    PreviewRange selection(AvailableText available) {
        if (anchor == null || anchor.equals(caret)) return null;
        Point start = anchor.compareTo(caret) <= 0 ? anchor : caret;
        Point end = anchor.compareTo(caret) <= 0 ? caret : anchor;
        // End stays symbolic until the source length is known. A prefix boundary is not EOF.
        if (start.row() == end.row() && end.offset() == Integer.MAX_VALUE
            && cache.endKnown(available, end.row()) && start.offset() == cache.sourceLength(available, end.row()))
            return null;
        return new PreviewRange(available, start.row(), start.offset(), end.row(), end.offset());
    }

    SystemClipboardController.Preparation capture(AvailableText text, int width, Consumer<PreviewRange> result) {
        if (!moves.pending()) throw new IllegalStateException("No pending movement");
        if (capture != null) capture.finish(null);
        capture = new Capture(text, width, result);
        return capture;
    }

    /** Navigation may discard later moves, but the copy still needs the in-flight reader and original points. */
    PreviewCursor stopMovement() {
        if (capture == null) {
            clearPending();
            return this;
        }
        capture.detached = true;
        var next = new PreviewCursor(cache.fork());
        next.left = left;
        next.caret = caret;
        next.anchor = anchor;
        return next;
    }

    private void clearPending() {
        clearSeek();
        preferredColumn = pendingVerticalRow = -1;
        moves.clear();
    }

    void extend(AvailableText text, int width, TuinkCommand command, IntConsumer reveal) {
        // A new keystroke supersedes a display seek, but can continue a vertical selection.
        if (!moves.pending()) clearSeek();
        if (moves.pending() || !move(text, width, command)) moves.add(command);
        else reveal.accept(caret.row());
    }

    boolean collect(AvailableText text, int width, IntConsumer reveal) {
        boolean changed = cache.collect();
        if (changed && cache.failure() != null) {
            clearPending();
            if (capture != null) capture.finish(null);
            return true;
        }
        changed |= adoptSeek(text, width);
        if (!moves.pending() || cache.busy()) return changed;
        int limit = capture == null ? moves.size() : capture.remaining;
        int count = moves.drain(limit, command -> {
            if (!move(text, width, command)) return false;
            reveal.accept(caret.row());
            return true;
        });
        if (capture != null) {
            capture.remaining -= count;
            if (capture.remaining == 0) capture.finish(selection(capture.text));
        }
        return changed || count > 0;
    }

    /** Only the clipboard drives a detached cursor. Its snapshot and remaining moves end at Ctrl+C. */
    private final class Capture implements SystemClipboardController.Preparation {
        private final AvailableText text;
        private final int width;
        private final Consumer<PreviewRange> result;
        private int remaining = moves.size();
        private boolean detached;

        Capture(AvailableText text, int width, Consumer<PreviewRange> result) {
            this.text = text;
            this.width = width;
            this.result = result;
        }

        @Override public void collect() {
            if (detached && capture == this) PreviewCursor.this.collect(text, width, row -> {});
        }

        @Override public void cancel() {
            if (capture != this) return;
            capture = null;
            if (detached) cache.close();
        }

        void finish(PreviewRange selection) {
            cancel();
            result.accept(selection);
        }
    }

    static int dataRow(AvailableText available, int row, boolean forward) {
        int result = Math.max(0, Math.min(row, available.count() - 1));
        if (available.isGap(result)) result += forward ? 1 : -1;
        return Math.max(0, Math.min(result, available.count() - 1));
    }

    private boolean move(AvailableText available, int width, TuinkCommand command) {
        if (pendingVerticalRow >= 0) return finishVerticalMove(available, width);
        boolean starting = anchor == null;
        int at = dataRow(available, caret.row(), true), offset = caret.offset();
        CharSequence value = cache.line(available, at);
        var geometry = value == null ? null : cache.geometry(available, at, left, width);
        if (value == null || geometry == null || !cache.hasOffset(available, at, offset)
            || !geometry.preparedOffset(Math.min(offset, cache.sourceLength(available, at)))) {
            // A dependent copy must make progress even when a different tab owns the next frame.
            requestSeek(at, offset);
            cache.prepare(available, at, 1, left, width, at, offset);
            return false;
        }
        offset = Math.min(offset, cache.sourceLength(available, at));
        if (starting) {
            preferredColumn = -1;
            anchor = caret = new Point(at, offset);
        }
        switch (command) {
            case CURSOR_SELECT_LEFT -> {
                if (offset > 0) offset = geometry.previousBoundary(offset);
                else if (at > 0) { at = dataRow(available, at - 1, false); offset = Integer.MAX_VALUE; }
            }
            case CURSOR_SELECT_RIGHT -> {
                if (offset < cache.sourceLength(available, at)) offset = geometry.nextBoundary(offset);
                else if (at + 1 < available.count()) { at = dataRow(available, at + 1, true); offset = 0; }
            }
            case CURSOR_SELECT_UP, CURSOR_SELECT_DOWN -> {
                if (preferredColumn < 0) preferredColumn = geometry.visualColumnAt(offset);
                pendingVerticalRow = dataRow(available, at + (command == TuinkCommand.CURSOR_SELECT_UP ? -1 : 1),
                    command == TuinkCommand.CURSOR_SELECT_DOWN);
                return finishVerticalMove(available, width);
            }
            case CURSOR_SELECT_HOME -> offset = 0;
            case CURSOR_SELECT_END -> offset = Integer.MAX_VALUE;
            case CURSOR_SELECT_DOCUMENT_START -> { at = dataRow(available, 0, true); offset = 0; }
            case CURSOR_SELECT_DOCUMENT_END -> { at = available.count() - 1; offset = Integer.MAX_VALUE; }
            default -> { }
        }
        preferredColumn = -1;
        return placeCaret(available, width, at, offset);
    }

    private boolean finishVerticalMove(AvailableText available, int width) {
        int at = pendingVerticalRow;
        // A short row may have scrolled left. Prepare the destination around the original column.
        int targetLeft = leftForColumn(preferredColumn, width);
        var target = cache.geometry(available, at, targetLeft, width);
        if (target == null) {
            cache.prepare(available, at, 1, targetLeft, width, -1, -1);
            return false;
        }
        int offset = target.offsetForVisualColumn(preferredColumn, TerminalText.Bias.NEAREST);
        pendingVerticalRow = -1;
        left = targetLeft;
        return placeCaret(available, width, at, offset);
    }

    private int leftForColumn(int column, int width) {
        int minimum = Math.max(0, column - width + 1);
        // At the end of a shorter row, show the text preceding the caret.
        if (column < left) return column < preferredColumn ? minimum : column;
        return Math.max(left, minimum);
    }

    private boolean placeCaret(AvailableText available, int width, int at, int offset) {
        caret = new Point(at, offset);
        var target = cache.geometry(available, at, left, width);
        CharSequence targetText = cache.line(available, at);
        if (target != null && targetText != null && cache.hasOffset(available, at, offset)
            && target.preparedOffset(Math.min(offset, cache.sourceLength(available, at)))) {
            clearSeek();
            int column = target.visualColumnAt(Math.min(offset, cache.sourceLength(available, at)));
            left = leftForColumn(column, width);
        } else requestSeek(at, offset);
        return true;
    }
}
