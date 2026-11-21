package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.style.*;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TreeDecorationTest {
    private static final WidgetStyleRole ROLE = new WidgetStyleRole("test.external.row");
    private static final CellStyle NORMAL = CellStyle.DEFAULT;
    private static final CellStyle ACCENT = new CellStyle(CellColor.BRIGHT_GREEN, CellColor.BLACK, true, false);
    private static final CellStyle SELECTED = new CellStyle(CellColor.BRIGHT_WHITE, CellColor.BLUE, false, false);
    private static final Theme THEME = key -> ROLE.equals(key) ? ACCENT
        : WidgetThemeKeys.LIST_ITEM_SELECTED_FOCUSED.equals(key) || WidgetThemeKeys.LIST_ITEM_SELECTED.equals(key) ? SELECTED : NORMAL;

    @Test void externalBadgeAndStylePreserveOpaqueActivationAndSelectionPriority() {
        Object first = new Object(), decorated = new Object();
        var tree = new TreeView<>(List.of(new TreeView.Item<>(first, "plain", 0, TreeView.Kind.LEAF),
            new TreeView.Item<>(decorated, "file.txt", 0, TreeView.Kind.LEAF, "", LabelPolicy.DEFAULT, new TreeView.Decoration("[M]", ROLE))), new TreeView.State(0, 0, 0));
        var placed = tree.layout(new Rect(0, 0, 30, 4)); var cells = new CellBuffer(4, 30);
        placed.paint(new Canvas(cells), THEME, WidgetState.FOCUSED);
        assertTrue(row(cells, 1).contains("[M] file.txt")); assertEquals(ACCENT, cells.get(1, 2).style());
        var clicked = placed.handle(new PointerEvent(1, 3, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()),
            new FocusContext(true, true, FocusSpace.root(placed.bounds())));
        assertSame(decorated, assertInstanceOf(TreeView.ItemPressed.class, clicked.output().orElseThrow()).value());
        var selected = tree.layout(placed.bounds(), new TreeView.State(1, 0, 0));
        selected.paint(new Canvas(cells), THEME, WidgetState.FOCUSED); assertEquals(SELECTED, cells.get(1, 2).style());
        var cursor = selected.cursorPosition(new FocusContext(true, true, FocusSpace.root(placed.bounds()))).orElseThrow();
        assertEquals(6, cursor.x());
        placed.paint(new Canvas(cells), THEME, new WidgetState(false, false)); assertNotEquals(ACCENT, cells.get(1, 2).style());
    }
    @Test void badgeScrollsWithTheLabelAndLeavesTrailingMetadataFixed() {
        var plain = new TreeView.Item<>("id", "a-very-long-filename.txt", 0, TreeView.Kind.LEAF, "SIZE");
        var decorated = new TreeView.Item<>("id", plain.label(), 0, plain.kind(), plain.trailingText(), LabelPolicy.DEFAULT, new TreeView.Decoration("[M]", ROLE));
        var tree = new TreeView<>(List.of(decorated), new TreeView.State(0, 0, 0));
        assertEquals(new TreeView<>(List.of(plain), TreeView.State.initial()).layout(new Rect(0, 0, 18, 4)).horizontalExtent() + 4,
            tree.layout(new Rect(0, 0, 18, 4)).horizontalExtent());
        var left = tree.layout(new Rect(0, 0, 18, 4)); var scrolled = tree.layout(new Rect(0, 0, 18, 4), new TreeView.State(0, 0, 3));
        var first = new CellBuffer(4, 18); var next = new CellBuffer(4, 18);
        left.paint(new Canvas(first), THEME, WidgetState.FOCUSED); scrolled.paint(new Canvas(next), THEME, WidgetState.FOCUSED);
        assertTrue(row(first, 0).contains("[M]")); assertTrue(row(next, 0).startsWith("M] a-"));
        assertTrue(row(first, 0).contains("SIZE")); assertTrue(row(next, 0).contains("SIZE"));
    }
    @Test void externalBadgeEscapesTerminalAndBidiControls() {
        var decoration = new TreeView.Decoration("\u001b[31m\n\u202e", ROLE);
        assertEquals("\\u001B[31m\\n\\u202E", decoration.badge());
        assertEquals(TreeView.Decoration.NONE, new TreeView.Item<>("v", "label", 0, TreeView.Kind.LEAF).decoration());
    }
    private static String row(CellBuffer cells, int row) {
        var text = new StringBuilder(); for (int col = 0; col < cells.cols(); col++) text.append(cells.get(row, col).grapheme()); return text.toString();
    }
}
