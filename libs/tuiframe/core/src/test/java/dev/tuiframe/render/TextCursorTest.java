package dev.tuiframe.render;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.screen.ScreenCursor;
import dev.tuiframe.style.*;
import org.junit.jupiter.api.Test;

class TextCursorTest {
    @Test void onlyTheCaretCellInvertsItsResolvedColorsIncludingSelectionAndBracketColors() {
        for (var style : new CellStyle[] {CellStyle.DEFAULT,
            new CellStyle(CellColor.BLACK, CellColor.BRIGHT_CYAN, false, false),
            new CellStyle(CellColor.BLACK, CellColor.BRIGHT_YELLOW, true, false),
            new CellStyle(CellColor.BRIGHT_WHITE, CellColor.BLACK, false, true, true)}) {
            var cells = new CellBuffer(1, 3);
            for (int column = 0; column < 3; column++) cells.set(0, column, "x", style);
            var cursor = TextCursor.paint(cells, ScreenCursor.visibleAt(new Point(1, 0)));
            assertEquals(style, cells.get(0, 0).style());
            assertEquals(style.inverted(), cells.get(0, 1).style());
            assertEquals(style, cells.get(0, 2).style());
            assertTrue(cursor.visible()); assertTrue(cursor.cellInverted());
            TextCursor.paint(cells, cursor);
            assertEquals(style.inverted(), cells.get(0, 1).style(), "A resolved cursor must not invert twice");
        }
    }

    @Test void wideGraphemeIsOneCaretAndHiddenCursorsDoNotModifyTheFrame() {
        var cells = new CellBuffer(1, 4); cells.set(0, 0, "中", CellStyle.DEFAULT);
        var cursor = TextCursor.paint(cells, ScreenCursor.visibleAt(new Point(1, 0)));
        assertEquals(new Point(0, 0), cursor.position());
        assertEquals(CellStyle.DEFAULT.inverted(), cells.get(0, 0).style());
        assertEquals(cells.get(0, 0).style(), cells.get(0, 1).style());
        assertTrue(cells.get(0, 1).continuation());
        assertEquals(ScreenCursor.hidden(), TextCursor.paint(cells, ScreenCursor.hidden()));
        assertEquals(CellStyle.DEFAULT, cells.get(0, 2).style());
    }
}
