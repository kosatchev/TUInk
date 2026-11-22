package dev.tuiframe.render;

import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.CellStyle;

/** Additive glyph emphasis for the visual caret column; backgrounds retain their meaning. */
public final class TextColumn {
    private TextColumn() {}
    public static CellStyle style(CellStyle base) { return base.emphasis(true, true); }

    public static void paint(CellBuffer cells, Rect bounds, int column) {
        if (column < bounds.x() || column >= bounds.rightExclusive() || column >= cells.cols()) return;
        for (int row = Math.max(0, bounds.y()); row < Math.min(cells.rows(), bounds.bottomExclusive()); row++) {
            int start = column;
            while (start > bounds.x() && cells.get(row, start).continuation()) start--;
            var cell = cells.get(row, start);
            if (!cell.continuation() && !cell.grapheme().isBlank()) cells.set(row, start, cell.grapheme(), style(cell.style()));
        }
    }
}
