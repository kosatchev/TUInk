package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import org.junit.jupiter.api.Test;

class DialogMessageTest {
    @Test void errorsUseTheSharedRoleAndRemainInsideTheirMessageArea() {
        var cells = new CellBuffer(4, 30);
        var error = CellStyle.fg(CellColor.RED);
        Theme theme = role -> role.equals(WidgetThemeKeys.MODAL_ERROR) ? error : CellStyle.DEFAULT;
        var bounds = new Rect(3, 2, 12, 1);
        DialogMessage.paint(new Canvas(cells), theme, bounds, "bad\npath: an excessively long error", true);
        assertEquals(error, cells.get(2, 3).style());
        assertEquals("b", cells.get(2, 3).grapheme());
        assertNotEquals(error, cells.get(1, 3).style());
        assertNotEquals(error, cells.get(2, 15).style());
        DialogMessage.paint(new Canvas(cells), theme, new Rect(3, 1, 12, 1), "Current: LF", false);
        assertEquals(CellStyle.DEFAULT, cells.get(1, 3).style());
    }
}
