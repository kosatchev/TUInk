package dev.tuink.tui;

import dev.tuiframe.text.TerminalText;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextChunkCursor;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.util.ArrayDeque;

/** Worker-only exact End or horizontal geometry, retaining a bounded window and unfinished grapheme. */
final class EndLineWindow {
    private static final int MAX_CLUSTER_UNITS = 64 * 1024;
    private static final int MAX_WINDOW_UNITS = 256 * 1024;
    private static final int ASCII_END_OVERSCAN = 1024;
    record Window(ImmutableText text, int sourceOffset, int sourceColumn, int sourceLength, int visualWidth) {}
    private record Piece(String text, int offset, int column) {}
    private record Joined(String pending, CharSequence chunk) implements CharSequence {
        @Override public int length() { return pending.length() + chunk.length(); }
        @Override public char charAt(int index) {
            java.util.Objects.checkIndex(index, length());
            return index < pending.length() ? pending.charAt(index) : chunk.charAt(index - pending.length());
        }
        @Override public CharSequence subSequence(int from, int to) { return TerminalText.slice(this, from, to); }
        @Override public String toString() { return copy(this, 0, length()); }
    }

    /** Null requests the canonical full-line fallback, for example for an oversized grapheme. */
    static Window read(TextChunkCursor chunks, int width, int tabWidth, TextReadOperation operation) throws IOException {
        return read(chunks, -1, width, tabWidth, operation);
    }

    /** Stops after the visible right boundary is proven; sourceLength is unknown unless EOF was actually read. */
    static Window readViewport(TextChunkCursor chunks, int left, int width, int tabWidth,
        TextReadOperation operation) throws IOException {
        if (left < 0) throw new IllegalArgumentException("Negative viewport column");
        return read(chunks, left, width, tabWidth, operation);
    }

    private static Window read(TextChunkCursor chunks, int left, int width, int tabWidth,
        TextReadOperation operation) throws IOException {
        if (width >= MAX_WINDOW_UNITS) return null;
        boolean end = left < 0;
        int wantedColumns = Math.max(1, width) + 1;
        long right = (long) Math.max(0, left) + Math.max(1, width);
        var pieces = new ArrayDeque<Piece>();
        String pending = "";
        int offset = 0, column = 0, retained = 0;
        boolean ended = false, covered = false, linearAsciiLine = true;
        while (chunks.next()) {
            operation.checkCancelled();
            CharSequence chunk = chunks.text();
            if (chunks.startUtf16() != (long) offset + pending.length())
                throw new IOException("Inconsistent line chunk offsets");
            if ((long) pending.length() + chunk.length() > MAX_CLUSTER_UNITS + 8193L) return null;
            CharSequence buffer = new Joined(pending, chunk);
            int committed = chunks.complete() ? buffer.length() : Math.max(0, buffer.length() - 1);
            int nextColumn = asciiColumn(buffer, committed, column, tabWidth, operation);
            if (nextColumn == -2) return null;
            linearAsciiLine &= nextColumn >= 0 && (long) nextColumn - column == committed;
            int retainColumns = end && linearAsciiLine ? Math.max(wantedColumns, ASCII_END_OVERSCAN) : wantedColumns;
            if (nextColumn < 0) {
                var cursor = TerminalText.graphemeCursor(buffer);
                committed = 0; nextColumn = column;
                int previousEnd = 0, previousWidth = 0;
                boolean previousTab = false, previous = false;
                int checked = 0;
                while (cursor.advance()) {
                    if ((checked++ & 1023) == 0) operation.checkCancelled();
                    if (cursor.end() - cursor.start() > MAX_CLUSTER_UNITS) return null;
                    if (previous) {
                        committed = previousEnd;
                        nextColumn = advance(nextColumn, previousWidth, previousTab, tabWidth);
                        if (nextColumn < 0) return null;
                    }
                    previous = true;
                    previousEnd = cursor.end(); previousWidth = cursor.width(); previousTab = cursor.isTab();
                }
                if (chunks.complete() && previous) {
                    committed = previousEnd;
                    nextColumn = advance(nextColumn, previousWidth, previousTab, tabWidth);
                    if (nextColumn < 0) return null;
                }
            }
            if (committed > 0) {
                // Earlier complete graphemes only contribute coordinates. Do not allocate
                // discarded text for every chunk of a distant horizontal viewport.
                if (end || nextColumn > left || !pieces.isEmpty()) {
                    int from = end && linearAsciiLine ? Math.max(0, committed - retainColumns) : 0;
                    pieces.addLast(new Piece(copy(buffer, from, committed), offset + from, column + from));
                    retained += committed - from;
                }
                offset = Math.addExact(offset, committed); column = nextColumn;
            }
            pending = copy(buffer, committed, buffer.length());
            // Drop only whole pieces, whose starts are proved grapheme boundaries.
            while (pieces.size() > 1) {
                Piece first = pieces.removeFirst();
                int retainFrom = end ? column - retainColumns : left;
                if (pieces.getFirst().column() > retainFrom) { pieces.addFirst(first); break; }
                retained -= first.text().length();
            }
            if (retained > MAX_WINDOW_UNITS) return null;
            if (chunks.complete()) {
                ended = true;
                if (!pending.isEmpty()) throw new IOException("Incomplete final grapheme");
                break;
            }
            if (!end && column >= right) { covered = true; break; }
        }
        operation.checkCancelled();
        if (!ended && !covered) throw new IOException("Line chunks ended before the requested range");
        if (pieces.isEmpty()) return new Window(ImmutableText.of(""), offset, column, ended ? offset : -1, column);
        Piece first = pieces.getFirst();
        var suffix = new StringBuilder(retained);
        for (Piece piece : pieces) suffix.append(piece.text());
        return new Window(ImmutableText.of(suffix), first.offset(), first.column(), ended ? offset : -1, column);
    }

    private static int advance(int column, int width, boolean tab, int tabWidth) {
        long next = (long) column + (tab ? tabWidth - column % tabWidth : Math.max(1, width));
        return next > Integer.MAX_VALUE ? -1 : (int) next;
    }

    /** Keep the final ASCII unit pending: a following chunk may extend its grapheme. */
    private static int asciiColumn(CharSequence text, int committed, int column, int tabWidth,
        TextReadOperation operation) throws IOException {
        for (int index = 0; index < text.length(); index++) {
            if ((index & 1023) == 0) operation.checkCancelled();
            char value = text.charAt(index);
            if (value > 0x7f || value == '\r' || value == '\n') return -1;
            if (index < committed) {
                column = advance(column, 1, value == '\t', tabWidth);
                if (column < 0) return -2;
            }
        }
        return column;
    }

    private static String copy(CharSequence source, int from, int to) {
        return from == to ? "" : new StringBuilder(to - from).append(source, from, to).toString();
    }
}
