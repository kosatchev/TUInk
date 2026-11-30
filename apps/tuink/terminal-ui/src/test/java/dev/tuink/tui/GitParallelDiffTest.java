package dev.tuink.tui;

import dev.tuink.editor.diff.TextComparison;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.widget.WidgetState;
import dev.tuink.tui.flow.DiffLayout;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GitParallelDiffTest {
    private static RepositoryHistory.FileDiff diff() {
        var files = GitDiffFilesTest.files(1);
        var rows = List.of(
            new TextComparison.Row('h', -1, -1, -1, "--- old"),
            new TextComparison.Row('h', -1, -1, -1, "+++ new"),
            new TextComparison.Row('@', -1, -1, -1, "@@ -1,4 +1,3 @@"),
            new TextComparison.Row(' ', 0, 0, 0, "same"),
            new TextComparison.Row('-', 1, -1, -1, "old 界\tname"),
            new TextComparison.Row('-', 2, -1, -1, "deleted"),
            new TextComparison.Row('+', -1, 1, 1, "new 👩‍💻name"),
            new TextComparison.Row(' ', 3, 2, 2, "tail"),
            new TextComparison.Row('@', -1, -1, -1, "@@ -9,0 +9,1 @@"),
            new TextComparison.Row('+', -1, 8, 8, "added"));
        return new RepositoryHistory.FileDiff(new RepositoryHistory.FileRequest(files, files.changes().getFirst()),
            new TextComparison(rows, List.of(2, 8), false, ""));
    }
    @Test void parallelPairsReplacementBlocksAndLeavesBlankCellsForUnmatchedSides() {
        var subject = diff(); var tab = new DiffTab(subject, 1, ignored -> {}, ignored -> {});
        var view = tab.diffFiles(); String copy = view.copyAll();
        tab.diffLayout(dev.tuink.tui.flow.DiffLayout.PARALLEL); tab.prepare(new Rect(0, 0, 82, 20), true);
        int paired = find(view, "old 界"), deleted = find(view, "deleted"), added = find(view, "added");
        String line = renderRow(tab, paired, 82);
        assertTrue(line.contains("old 界  name"), line); assertTrue(line.contains("new 👩‍💻name"));
        assertEquals("│", CellText.clip(line, 40, 1)); assertEquals(81, CellText.width(line));
        assertTrue(CellText.clip(renderRow(tab, deleted, 82), 41, 40).isBlank());
        assertTrue(CellText.clip(renderRow(tab, added, 82), 0, 40).isBlank());
        assertEquals(5, java.util.stream.IntStream.range(0, view.size()).filter(view::parallelRow).count());
        assertEquals(copy, view.copyAll());
        assertEquals(2, view.spans(paired).size());
    }
    @Test void modeAndResizeKeepSelectionAndEachSideRetainsItsSourceCoordinates() {
        var tab = new DiffTab(diff(), 1, ignored -> {}, ignored -> {});
        var view = tab.diffFiles(); int old = find(view, "old 界"); tab.select(old);
        String oldKey = view.row(old).key(); view.width(81); view.mode(dev.tuink.tui.flow.DiffLayout.PARALLEL);
        assertEquals(tab.selectedIndex(), view.index(oldKey, 0));
        assertEquals('+', tab.selected().marker());
        view.pointerSide(tab.selectedIndex(), 2); assertEquals('-', tab.selected().marker());
        view.selectBefore(false); assertEquals(1, tab.selected().sourceLine());
        view.width(30); assertFalse(view.parallel()); assertEquals(dev.tuink.tui.flow.DiffLayout.PARALLEL, view.mode());
        assertTrue(view.rows().stream().anyMatch(row -> row.text().contains("showing Unified")));
        view.width(81); assertTrue(view.parallel()); assertEquals('+', tab.selected().marker());
        assertTrue(view.row(view.header(0)).text().startsWith("▾"));
    }
    @Test void scrollingBothPanesKeepsGuttersAndSeparatorFixedAndFindSeesHiddenText() {
        var original = diff();
        var rows = original.rows().stream().map(row -> row.marker() == '+' || row.marker() == '-'
            ? new TextComparison.Row(row.marker(), row.before(), row.after(), row.sourceLine(), row.text() + " tail".repeat(20)) : row).toList();
        var tab = new DiffTab(new RepositoryHistory.FileDiff(original.request(), new TextComparison(rows, original.hunks(), false, "")), 1, ignored -> {}, ignored -> {});
        var view = tab.diffFiles(); tab.diffLayout(dev.tuink.tui.flow.DiffLayout.PARALLEL); tab.prepare(new Rect(0, 0, 46, 20), true);
        int index = find(view, "old 界"); tab.select(index);
        String start = renderRow(tab, index, 46);
        tab.scroll(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT)); assertEquals(8, tab.horizontalOffset());
        String shifted = renderRow(tab, index, 46);
        assertEquals(CellText.clip(start, 0, 8), CellText.clip(shifted, 0, 8));
        assertEquals("│", CellText.clip(shifted, 22, 1));
        assertEquals(CellText.clip(start, 23, 8), CellText.clip(shifted, 23, 8));
        assertEquals(45, CellText.width(shifted));
        assertTrue(view.text(index).contains("old 界")); assertTrue(view.text(index).contains("new 👩‍💻name"));
        view.selectBefore(true); assertEquals('-', view.selectedContent(index).marker());
        view.selectBefore(false); assertEquals('+', view.selectedContent(index).marker());
    }
    @Test void verticalWheelPansThreeRowsInBothLayoutsAndRetainsTheSelection() {
        var bounds = new Rect(0, 0, 82, 5);
        for (var layout : DiffLayout.values()) {
            try (var tab = new DiffTab(diff(), 1, ignored -> {}, ignored -> {})) {
                tab.diffLayout(layout);
                var list = tab.prepare(bounds, true).list;
                var body = list.contentBounds();
                int before = list.state().firstVisibleIndex(), selected = tab.selectedIndex();

                tab.scroll(new PointerEvent(body.y(), body.x() + 5, PointerEvent.Kind.SCROLL_DOWN,
                    PointerEvent.Button.NONE, Set.of()));
                assertEquals(before + 3, tab.prepare(bounds, true).list.state().firstVisibleIndex(), layout.name());
                assertEquals(selected, tab.selectedIndex());

                tab.scroll(new PointerEvent(body.y(), body.x() + 5, PointerEvent.Kind.SCROLL_UP,
                    PointerEvent.Button.NONE, Set.of()));
                assertEquals(before, tab.prepare(bounds, true).list.state().firstVisibleIndex(), layout.name());
                assertEquals(selected, tab.selectedIndex());
            }
        }
    }
    private static String renderRow(DiffTab tab, int index, int columns) {
        var placed = tab.prepare(new Rect(0, 0, columns, 20), true);
        var buffer = new CellBuffer(20, columns);
        placed.paint(new Canvas(buffer), new TerminalEditorApp().explorerWidgetTheme(true), new WidgetState(true, true));
        int y = placed.list.contentBounds().y() + index - placed.list.state().firstVisibleIndex();
        var text = new StringBuilder();
        for (int x = 0; x < columns; x++) if (!buffer.get(y, x).continuation()) text.append(buffer.get(y, x).grapheme());
        return CellText.clip(text.toString(), 0, columns - 1);
    }
    private static int find(GitDiffFiles view, String text) {
        return java.util.stream.IntStream.range(0, view.size()).filter(i -> view.row(i).kind() == GitDiffFiles.Kind.DIFF
            && view.text(i).contains(text)).findFirst().orElseThrow();
    }
}
