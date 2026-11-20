package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.CellStyle;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.search.SearchPreferences;
import java.util.List;
import org.junit.jupiter.api.Test;

class SharedSearchSettingsDialogTest {
    @Test void commonDefaultsAndFileOnlyControlsAreNamedExplicitlyAndFitTheSmallestExpandedDialog() {
        var defaults = SearchPreferences.defaults();
        var state = new ProjectSearchSettingsDialog.State(defaults);
        state.encoding = DocumentOpenMode.UTF_16BE;
        for (int width : List.of(38, 44, 66, 80)) {
            var placed = ProjectSearchSettingsDialog.place(state, new Rect(0, 0, width, 20));
            assertFalse(placed.compact());
            for (var target : placed.scope().targets()) assertTrue(placed.bounds().contains(target.placement().bounds()), target.id().toString());
            var cells = new CellBuffer(20, width);
            placed.paint(new Canvas(cells), role -> CellStyle.DEFAULT);
            String screen = screen(cells);
            assertTrue(screen.contains("Search defaults"), screen);
            assertFalse(screen.contains("Project search defaults"));
            assertTrue(screen.contains("Search while typing"));
            assertTrue(screen.contains("Files: add gitignore"));
            assertTrue(screen.contains("Files: add hidden"));
            assertTrue(screen.contains("Files exclude:"));
            assertTrue(screen.contains("Files encoding:"));
            assertTrue(screen.contains("Results (1–100000):"));
        }
        state.automatic = false; state.matches.set("123");
        var selected = state.preferences();
        assertFalse(selected.automatic()); assertEquals(123, selected.maximumMatches());
        assertEquals(defaults.exclusions(), selected.exclusions());
        assertEquals(defaults.maximumFileMiB(), selected.maximumFileMiB());
        assertEquals(DocumentOpenMode.UTF_16BE, selected.encoding());
    }
    private static String screen(CellBuffer cells) {
        var text = new StringBuilder();
        for (int row = 0; row < cells.rows(); row++) {
            for (int col = 0; col < cells.cols(); col++) text.append(cells.get(row, col).grapheme());
            text.append('\n');
        }
        return text.toString();
    }
}
