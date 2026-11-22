package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.flow.TextViewPreferences.Feature.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import dev.tuink.editor.diff.TextComparison;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuiframe.surface.ReadOnlyTextSurface.Position;
import dev.tuink.tui.flow.*;
import dev.tuink.tui.render.EditorStyleAdapter;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GitTextPreferencesTest {
    private static final Rect BOUNDS = new Rect(0, 0, 100, 20);

    @Test void commitHeadersAndEmptyFileListsHaveNoLineNumberGutter() {
        for (int count : new int[] {0, 1}) for (var layout : DiffLayout.values()) {
            var files = GitDiffFilesTest.files(count);
            try (var tab = new GitHistoryTab(files.request().page(), 1, ignored -> {})) {
                tab.accept(files); tab.diffLayout(layout);
                tab.select(0);
                assertTrue(tab.textOptions().activeLineNumber());
                assertTrue(tab.diffFiles().numberRanges(0).isEmpty());
                var placed = tab.prepare(BOUNDS, true);
                assertDoesNotThrow(() -> paint(placed));
                assertTrue(tab.rowLabel(0).startsWith("Commit:"));
                tab.select(tab.diffFiles().firstFile());
                var selected = tab.prepare(BOUNDS, true);
                assertDoesNotThrow(() -> paint(selected));
            }
        }
    }

    @Test void parallelColumnsUseTheSameVisualPositionOnBothSidesAndNumberOptionsCanBothBeDisabled() {
        try (var tab = tab(row('-', 0, "\t界ab"), row('+', 0, "0123界cd"))) {
            tab.diffLayout(DiffLayout.PARALLEL);
            var placed = tab.prepare(BOUNDS, true);
            int index = tab.diffFiles().sourceIndex(0, 0);
            var left = tab.textContent(index, true); var right = tab.textContent(index, false);
            int y = placed.list.contentBounds().y() + index - placed.list.state().firstVisibleIndex();
            int x = placed.list.contentBounds().x() + tab.textPane(left).x() + 4;
            pointer(placed, PointerEvent.Kind.PRESS, y, x); pointer(placed, PointerEvent.Kind.RELEASE, y, x);
            placed = tab.prepare(BOUNDS, true);
            var cells = paint(placed);
            int rightX = placed.list.contentBounds().x() + tab.textPane(right).x() + 4;
            assertTrue(cells.get(y, x).style().underline());
            assertTrue(cells.get(y, rightX).style().underline());
            assertTrue(cells.get(y, x + 1).continuation());
            assertEquals(cells.get(y, x).style(), cells.get(y, x + 1).style());
            assertFalse(cells.get(y, x + 2).style().underline());
            var theme = new TerminalEditorApp().explorerWidgetTheme(true);
            for (var number : tab.diffFiles().numberRanges(index))
                assertEquals(theme.resolveStyle(WidgetThemeKeys.TEXT_LINE_NUMBER_ACTIVE), cells.get(y, number.x()).style());

            tab.textOptions(tab.textOptions().with(ACTIVE_LINE_NUMBER, false).with(LINE_NUMBERS, false));
            placed = tab.prepare(BOUNDS, true);
            assertEquals(2, tab.textPane(left).x());
            assertTrue(tab.diffFiles().numberRanges(index).isEmpty());
            assertTrue(tab.diffFiles().gutter(index).startsWith("- "));
            assertNotNull(placed.cursor().orElse(null), "Changing the gutter retains the text caret");
        }
    }

    @Test void automaticMatchesUseBrightColorsWhileTheActualSelectionKeepsItsAccent() {
        try (var tab = tab(row(' ', 0, "foo foo"))) {
            tab.textOptions(tab.textOptions().with(SELECTION_MATCHES, true));
            var placed = tab.prepare(BOUNDS, true);
            int index = tab.diffFiles().sourceIndex(0, 0), x = tab.textPane(tab.textContent(index, true)).x();
            int y = placed.list.contentBounds().y() + index - placed.list.state().firstVisibleIndex();
            pointer(placed, PointerEvent.Kind.PRESS, y, x);
            pointer(placed, PointerEvent.Kind.DRAG, y, x + 3);
            pointer(placed, PointerEvent.Kind.RELEASE, y, x + 3);
            placed = tab.prepare(BOUNDS, true); var cells = paint(placed);
            var host = new TerminalEditorApp();
            assertEquals(EditorStyleAdapter.toCell(host.styles.windows().renderSelection()), cells.get(y, x).style());
            assertEquals(host.explorerWidgetTheme(true).resolveStyle(WidgetThemeKeys.SEARCH_MATCH), cells.get(y, x + 4).style());
            assertEquals("foo", tab.copiedText());
        }
    }

    @Test void bracketMatchingNeverJoinsDifferentVersionsOrHunks() {
        var options = TextViewPreferences.defaults(TextViewPreferences.View.DIFF).with(BRACKET_PAIR, true);
        try (var tab = tab(row('-', 0, "("), row('+', 0, ")"),
            new TextComparison.Row('@', -1, -1, -1, "@@ gap @@"), row(' ', 99, ")"));
             var highlights = new GitTextHighlights()) {
            tab.prepare(BOUNDS, true);
            var content = tab.textContent(tab.diffFiles().sourceIndex(0, 0), true);
            var selection = new GitTextSelection(tab, content);
            selection.select(new Position(0, 0), false);
            highlights.prepare(selection, options, false);
            for (int line = 0; line < content.size(); line++) assertFalse(highlights.partner(content, line, 0, 1));
        }
        try (var tab = tab(row(' ', 0, "("), row(' ', 1, ")")); var highlights = new GitTextHighlights()) {
            tab.prepare(BOUNDS, true);
            var content = tab.textContent(tab.diffFiles().sourceIndex(0, 0), true);
            var selection = new GitTextSelection(tab, content);
            highlights.prepare(selection, options, false);
            assertFalse(highlights.partner(content, 0, 0, 1));
            assertTrue(highlights.partner(content, 1, 0, 1));
        }
    }

    private static CellBuffer paint(GitTextTab.Placement placed) {
        var cells = new CellBuffer(BOUNDS.height(), BOUNDS.width());
        placed.paint(new Canvas(cells), new TerminalEditorApp().explorerWidgetTheme(true), WidgetState.FOCUSED);
        return cells;
    }
    private static void pointer(GitTextTab.Placement placed, PointerEvent.Kind kind, int y, int x) {
        placed.handle(new PointerEvent(y, x, kind, kind == PointerEvent.Kind.RELEASE ? PointerEvent.Button.NONE : PointerEvent.Button.LEFT, Set.of()),
            new FocusContext(true, true, FocusSpace.root(BOUNDS)));
    }
    private static TextComparison.Row row(char marker, int line, String text) {
        return new TextComparison.Row(marker, marker == '+' ? -1 : line, marker == '-' ? -1 : line, line, text);
    }
    private static DiffTab tab(TextComparison.Row... rows) {
        var files = GitDiffFilesTest.files(1); var request = new RepositoryHistory.FileRequest(files, files.changes().getFirst());
        return new DiffTab(new RepositoryHistory.FileDiff(request, new TextComparison(List.of(rows), List.of(), false, "")), 1, ignored -> {}, ignored -> {});
    }
}
