package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class TreeViewStrikethroughTest {
    @Test void aSelectedMissingNameRetainsItsColorAndStrikeWhileItsBadgeRemainsReadable() {
        var deleted = new WidgetStyleRole("deleted");
        var item = new TreeView.Item<>("file", "file.txt", 0, TreeView.Kind.LEAF, "", LabelPolicy.DEFAULT,
            new TreeView.Decoration("[D]", deleted, true));
        var selected = new CellStyle(CellColor.BRIGHT_WHITE, CellColor.CYAN, false, false);
        Theme theme = role -> role.equals(deleted) ? CellStyle.fg(CellColor.BRIGHT_RED)
            : role.equals(WidgetThemeKeys.LIST_ITEM_SELECTED_FOCUSED) ? selected : CellStyle.DEFAULT;
        var cells = new CellBuffer(3, 30);
        new TreeView<>(List.of(item), TreeView.State.initial()).layout(new Rect(0, 0, 30, 3))
            .paint(new Canvas(cells), theme, WidgetState.FOCUSED);
        int first = -1;
        for (int x = 0; x < cells.cols(); x++) if (cells.get(0, x).grapheme().equals("f")) { first = x; break; }
        assertTrue(first >= 0);
        assertEquals(CellColor.BRIGHT_RED, cells.get(0, first).style().fg());
        assertEquals(CellColor.CYAN, cells.get(0, first).style().bg());
        assertTrue(cells.get(0, first).style().strikethrough());
        assertFalse(cells.get(0, first - 2).style().strikethrough());
    }
}
