package dev.tuink.tui;

import dev.tuink.editor.diff.TextComparison;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.CellText;
import java.util.List;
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
        var subject = diff(); var view = GitDiffFiles.commit(subject.request().files());
        view.initial(subject); String copy = view.copyAll();
        view.width(81); view.mode(dev.tuink.tui.flow.DiffLayout.PARALLEL);
        int paired = find(view, "old 界"), deleted = find(view, "deleted"), added = find(view, "added");
        String line = view.display(paired, 0, 81);
        assertTrue(line.contains("old 界\\tname")); assertTrue(line.contains("new 👩‍💻name"));
        assertEquals("│", CellText.clip(line, 40, 1)); assertEquals(81, CellText.width(line));
        assertEquals(line, view.display(paired, 0, 82)); // An absent scrollbar leaves an extra cell.
        assertTrue(CellText.clip(view.display(deleted, 0, 81), 41, 40).isBlank());
        assertTrue(CellText.clip(view.display(added, 0, 81), 0, 40).isBlank());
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
        view.searchSide(tab.selectedIndex(), "new"); assertEquals(1, tab.selected().sourceLine());
        view.width(30); assertFalse(view.parallel()); assertEquals(dev.tuink.tui.flow.DiffLayout.PARALLEL, view.mode());
        assertTrue(view.rows().stream().anyMatch(row -> row.text().contains("showing Unified")));
        view.width(81); assertTrue(view.parallel()); assertEquals('+', tab.selected().marker());
        assertTrue(view.row(view.header(0)).text().startsWith("▾"));
    }
    @Test void scrollingBothPanesKeepsGuttersAndSeparatorFixedAndFindSeesHiddenText() {
        var view = GitDiffFiles.commit(diff().request().files()); view.initial(diff());
        view.width(45); view.mode(dev.tuink.tui.flow.DiffLayout.PARALLEL);
        int index = find(view, "old 界"); String start = view.display(index, 0, 45), shifted = view.display(index, 8, 45);
        assertEquals(CellText.clip(start, 0, 8), CellText.clip(shifted, 0, 8));
        assertEquals("│", CellText.clip(shifted, 22, 1));
        assertEquals(CellText.clip(start, 23, 8), CellText.clip(shifted, 23, 8));
        assertEquals(45, CellText.width(shifted));
        assertTrue(view.text(index).contains("old 界")); assertTrue(view.text(index).contains("new 👩‍💻name"));
        view.searchSide(index, "old"); assertEquals('-', view.selectedContent(index).marker());
        view.searchSide(index, "new"); assertEquals('+', view.selectedContent(index).marker());
    }
    private static int find(GitDiffFiles view, String text) {
        return java.util.stream.IntStream.range(0, view.size()).filter(i -> view.row(i).kind() == GitDiffFiles.Kind.DIFF
            && view.text(i).contains(text)).findFirst().orElseThrow();
    }
}
