package dev.tuiframe.render;

import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.screen.ScreenCursor;

/** Final text caret overlay: invert one complete grapheme after resolving its other styles. */
public final class TextCursor {
    private TextCursor() {}

    public static ScreenCursor paint(CellBuffer cells, ScreenCursor cursor) {
        if (!cursor.visible() || cursor.cellInverted()) return cursor;
        int row = cursor.position().y(), column = cursor.position().x();
        if (row < 0 || row >= cells.rows() || column < 0 || column >= cells.cols()) return ScreenCursor.hidden();
        while (column > 0 && cells.get(row, column).continuation()) column--;
        var cell = cells.get(row, column);
        cells.set(row, column, cell.grapheme(), cell.style().inverted());
        return new ScreenCursor(new Point(column, row), true, true);
    }
}
