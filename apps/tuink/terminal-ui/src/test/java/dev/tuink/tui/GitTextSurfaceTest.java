package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.diff.TextComparison;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuiframe.surface.ReadOnlyTextSurface.Position;
import dev.tuink.tui.flow.DiffLayout;
import dev.tuink.tui.flow.SearchFocus;
import dev.tuink.tui.ui.SearchBarView;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GitTextSurfaceTest {
    @Test void doubleClickAndWholeWordDragCopyOnlyTextFromTheChosenDiffSide() {
        for (var mode : DiffLayout.values()) try (var tab = tab(row('-', 0, "\told_word tail"), row('+', 0, "\tnew_word tail"))) {
            tab.diffLayout(mode);
            for (boolean before : new boolean[] {true, false}) {
                var placed = tab.prepare(BOUNDS, true);
                int index = tab.diffFiles().sourceIndex(0, before ? 0 : 1);
                var content = tab.textContent(index, before);
                int x = placed.list.contentBounds().x() + tab.textPane(content).x() + 6;
                int y = placed.list.contentBounds().y() + index - placed.list.state().firstVisibleIndex();
                for (var kind : new PointerEvent.Kind[] {PointerEvent.Kind.PRESS, PointerEvent.Kind.RELEASE, PointerEvent.Kind.PRESS}) {
                    tab.prepare(BOUNDS, true).handle(new PointerEvent(y, x, kind, PointerEvent.Button.LEFT, Set.of()), focus(BOUNDS));
                }
                assertEquals(before ? "old_word" : "new_word", tab.copiedText());
                tab.prepare(BOUNDS, true).handle(new PointerEvent(y, x + 9, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT, Set.of()), focus(BOUNDS));
                assertEquals(before ? "old_word tail" : "new_word tail", tab.copiedText());
                tab.prepare(BOUNDS, true).handle(new PointerEvent(y, x + 9, PointerEvent.Kind.RELEASE, PointerEvent.Button.NONE, Set.of()), focus(BOUNDS));
            }
        }
    }
    private static final Rect BOUNDS = new Rect(0, 0, 100, 20);
    private static DiffTab tab(TextComparison.Row... rows) {
        var files = GitDiffFilesTest.files(1);
        var request = new RepositoryHistory.FileRequest(files, files.changes().getFirst());
        return new DiffTab(new RepositoryHistory.FileDiff(request, new TextComparison(List.of(rows), List.of(), false, "")), 1, ignored -> {}, ignored -> {});
    }
    private static TextComparison.Row row(char marker, int line, String text) {
        return new TextComparison.Row(marker, marker == '+' ? -1 : line, marker == '-' ? -1 : line, line, text);
    }
    private static void query(GitTextTab tab, String value) {
        tab.commands().search().execute(PresentationCommands.SearchAction.OPEN);
        tab.query.set(value); tab.prepare(BOUNDS, true);
    }
    private static void next(GitTextTab tab) { tab.commands().search().execute(PresentationCommands.SearchAction.NEXT); }
    private static FocusContext focus(Rect bounds) { return new FocusContext(true, true, FocusSpace.root(bounds)); }

    @Test void findNavigatesEachOccurrenceAndCopiesOnlyTheMatchingRawText() {
        try (var tab = tab(row(' ', 0, "foo foo"), row('+', 1, "FOO foobar"))) {
            query(tab, "foo"); assertEquals(4, tab.searchState.hits().size());
            next(tab); var first = tab.searchState.active(); assertEquals(0, first.start());
            assertEquals("foo", tab.copiedText()); next(tab); assertEquals(4, tab.searchState.active().start());
            assertEquals(first.row(), tab.selectedIndex()); next(tab); assertEquals("FOO", tab.copiedText());
            tab.commands().search().execute(PresentationCommands.SearchAction.PREVIOUS);
            assertEquals(4, tab.searchState.active().start());
            tab.searchOptions(new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, true));
            tab.prepare(BOUNDS, true); assertEquals(2, tab.searchState.hits().size());
            tab.searchOptions(new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING, true));
            tab.prepare(BOUNDS, true); assertEquals(3, tab.searchState.hits().size());
        }
    }
    @Test void sharedUnicodeWildcardAndRegexSemanticsApplyToRawTextWithoutGutters() {
        try (var tab = tab(row(' ', 72, "Σ σ ς"), row('+', 73, "\tfoo42 e\u0301界"))) {
            query(tab, "σ"); assertEquals(3, tab.searchState.hits().size());
            query(tab, "73"); assertTrue(tab.searchState.hits().isEmpty());
            query(tab, "@@"); assertTrue(tab.searchState.hits().isEmpty());
            query(tab, "\\t"); assertTrue(tab.searchState.hits().isEmpty());
            query(tab, "\t"); assertEquals(1, tab.searchState.hits().size()); next(tab); assertEquals("\t", tab.copiedText());
            tab.searchOptions(new SearchOptions(false, SearchOptions.MatchMode.WILDCARD));
            query(tab, "foo??"); assertEquals(1, tab.searchState.hits().size()); next(tab); assertEquals("foo42", tab.copiedText());
            tab.searchOptions(new SearchOptions(false, SearchOptions.MatchMode.REGEX));
            query(tab, "foo[0-9]+"); next(tab); assertEquals("foo42", tab.copiedText());
            query(tab, "["); assertTrue(tab.searchState.hits().isEmpty()); assertFalse(tab.searchState.status().isEmpty());
            query(tab, "foo42"); next(tab); assertEquals("foo42", tab.copiedText());
        }
    }
    @Test void parallelSearchVisitsBothSidesAndCannotSearchCollapsedContent() {
        try (var tab = tab(row('-', 0, "needle old needle"), row('+', 0, "needle new"))) {
            tab.diffLayout(DiffLayout.PARALLEL); query(tab, "needle");
            assertEquals(3, tab.searchState.hits().size());
            next(tab); assertTrue(tab.diffFiles().beforeSelected()); assertEquals(0, tab.searchState.active().start());
            next(tab); assertTrue(tab.diffFiles().beforeSelected()); assertEquals(11, tab.searchState.active().start());
            next(tab); assertFalse(tab.diffFiles().beforeSelected()); assertEquals("needle", tab.copiedText());
            tab.diffFiles().collapse(tab.diffFiles().firstFile()); tab.prepare(BOUNDS, true);
            assertTrue(tab.searchState.hits().isEmpty()); assertNull(tab.searchState.active());
            tab.diffFiles().expand(tab.diffFiles().firstFile(), true); tab.prepare(BOUNDS, true);
            assertEquals(3, tab.searchState.hits().size());
            tab.diffLayout(DiffLayout.UNIFIED); tab.prepare(BOUNDS, true);
            assertEquals(3, tab.searchState.hits().size()); next(tab); assertEquals("needle", tab.copiedText());
        }
    }
    @Test void longLineFindRevealsAndHighlightsTheExactOccurrence() {
        try (var tab = tab(row('+', 0, "x".repeat(30_000) + "needle"))) {
            query(tab, "needle"); next(tab); assertTrue(tab.horizontalOffset() > 29_000);
            var placed = tab.prepare(BOUNDS, true);
            var buffer = new CellBuffer(BOUNDS.height(), BOUNDS.width());
            var theme = new TerminalEditorApp().explorerWidgetTheme(true);
            placed.paint(new Canvas(buffer), theme, new WidgetState(true, true));
            int y = placed.list.contentBounds().y() + tab.selectedIndex() - placed.list.state().firstVisibleIndex();
            StringBuilder text = new StringBuilder();
            for (int col = 0; col < BOUNDS.width(); col++) text.append(buffer.get(y, col).grapheme());
            int found = text.indexOf("needle"); assertTrue(found >= 14, text.toString());
            assertEquals(theme.resolveStyle(WidgetThemeKeys.SEARCH_CURRENT_MATCH), buffer.get(y, found).style());
            assertEquals("needle", tab.copiedText());
        }
    }
    @Test void keyboardKeepsPreferredColumnAndUsesVisualColumnsAfterWideCharacters() {
        try (var tab = tab(row(' ', 0, "0123456789"), row(' ', 1, "x"), row(' ', 2, "0123456789"), row(' ', 3, "界x"), row(' ', 4, "abcd"))) {
            tab.prepare(BOUNDS, true);
            var content = tab.textContent(tab.diffFiles().index("file:0:row:0", 0), false);
            var selection = new GitTextSelection(tab, content);
            selection.select(new Position(0, 8), false);
            selection.key(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), 10); selection.key(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), 10);
            assertEquals(new Position(2, 8), selection.caret);
            selection.select(new Position(3, 1), false); selection.key(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), 10);
            assertEquals(new Position(4, 2), selection.caret);
        }
    }
    @Test void edgeSelectionRepeatsWithoutMouseMotionAndLayoutChangesReleaseCapture() {
        var rows = new ArrayList<TextComparison.Row>();
        for (int i = 0; i < 80; i++) rows.add(row(' ', i, "line " + i));
        try (var tab = tab(rows.toArray(TextComparison.Row[]::new))) {
            var bounds = new Rect(0, 0, 80, 10); var placed = tab.prepare(bounds, true);
            int row = tab.diffFiles().index("file:0:row:0", 0); tab.select(row); placed = tab.prepare(bounds, true);
            int y = placed.list.contentBounds().y() + row - placed.list.state().firstVisibleIndex();
            placed.handle(new PointerEvent(y, 14, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()), focus(bounds));
            placed.handle(new PointerEvent(bounds.bottomExclusive() + 3, 20, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT, Set.of()), focus(bounds));
            assertTrue(placed.pointerCaptureActive()); assertTrue(tab.nanosUntilRepeat(System.nanoTime()) >= 0);
            int selected = tab.selectedIndex(); tab.prepare(bounds, true);
            assertTrue(tab.repeatIfDue(System.nanoTime() + 100_000_000L)); assertTrue(tab.selectedIndex() > selected);
            tab.diffLayout(DiffLayout.PARALLEL);
            assertFalse(placed.pointerCaptureActive()); assertEquals(-1, tab.nanosUntilRepeat(System.nanoTime()));
        }
    }
    @Test void narrowSearchUsesTheSharedControlsAndHandlesCaseWordAndModeChanges() {
        try (var tab = tab(row(' ', 0, "foo FOO foobar"))) {
            query(tab, "foo"); var bounds = new Rect(0, 0, 26, 16); var placed = tab.prepare(bounds, true);
            assertTrue(placed.search.text().split("\n", -1).length > 1);
            assertTrue(placed.search.focusScope().target(SearchFocus.WORD).isPresent());
            tab.applySearchAction(SearchBarView.Action.TOGGLE_CASE); assertEquals(2, tab.searchState.hits().size());
            tab.applySearchAction(SearchBarView.Action.TOGGLE_WORD); assertEquals(1, tab.searchState.hits().size());
            assertDoesNotThrow(() -> placed.paint(new Canvas(new CellBuffer(16, 26)), new TerminalEditorApp().explorerWidgetTheme(true), new WidgetState(true, true)));
        }
    }
    @Test void largeLineNumbersShareGutterGeometryWithMouseSelection() {
        try (var tab = tab(row(' ', 1_234_567, "needle tail"))) {
            var placed = tab.prepare(BOUNDS, true);
            int row = tab.diffFiles().sourceIndex(0, 0);
            var pane = tab.textPane(tab.textContent(row, false));
            assertEquals(18, pane.x());
            int y = placed.list.contentBounds().y() + row - placed.list.state().firstVisibleIndex();
            placed.handle(new PointerEvent(y, pane.x(), PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()), focus(BOUNDS));
            placed.handle(new PointerEvent(y, pane.x() + 6, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT, Set.of()), focus(BOUNDS));
            placed.handle(new PointerEvent(y, pane.x() + 6, PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT, Set.of()), focus(BOUNDS));
            assertEquals("needle", tab.copiedText());
        }
    }
    @Test void closingAProjectionRetiresFramesAndReleasesRenderMemory() {
        var budget = dev.tuiframe.memory.RenderMemoryBudget.bounded(8L << 20);
        var tab = tab(row(' ', 0, "needle"));
        tab.configure(4, SearchOptions.DEFAULT, budget, ignored -> {});
        var placed = tab.prepare(BOUNDS, true);
        var canvas = new Canvas(new CellBuffer(20, 100)); var theme = new TerminalEditorApp().explorerWidgetTheme(true);
        placed.paint(canvas, theme, new WidgetState(true, true)); assertTrue(budget.usedBytes() > 0);
        tab.close(); assertEquals(0, budget.usedBytes());
        assertDoesNotThrow(() -> placed.paint(canvas, theme, new WidgetState(true, true)));
        assertNull(tab.textContent(tab.selectedIndex(), false)); assertEquals(0, budget.usedBytes());
    }
    @Test void historicalFileSharesTextSelectionAndPreservesOriginalLineTerminators() {
        var files = GitDiffFilesTest.files(1);
        var request = new RepositoryHistory.VersionRequest(new RepositoryHistory.FileRequest(files, files.changes().getFirst()), RepositoryHistory.Side.AFTER);
        var version = new RepositoryHistory.Version(request, "1".repeat(40), files.changes().getFirst().path(), "2".repeat(40),
            "100644", List.of("\tfoo foo\r\n", "界end\r\n"), "");
        try (var tab = new GitRevisionTab(version, 1, ignored -> {})) {
            tab.prepare(BOUNDS, true);
            tab.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
            assertEquals("\tfoo foo\r\n界end\r\n", tab.copiedText());
            query(tab, "foo"); assertEquals(2, tab.searchState.hits().size());
            next(tab); assertEquals("foo", tab.copiedText()); next(tab); assertEquals(5, tab.searchState.active().start());
            assertEquals("foo", tab.copiedText());
            query(tab, "100644"); assertTrue(tab.searchState.hits().isEmpty());
        }
    }
    @Test void searchLimitsAreExplicitAndNeverPublishPartialFailedResults() {
        try (var tab = tab(row(' ', 0, "x ".repeat(10_002)))) {
            query(tab, "x"); assertEquals(10_000, tab.searchState.hits().size());
            assertTrue(tab.searchState.status().contains("10000+"));
            String copied = tab.copiedText();
            var refused = new GitTextSearch(tab, 0); refused.update(new SearchOptions(true, SearchOptions.MatchMode.REGEX));
            assertTrue(refused.hits().isEmpty()); assertFalse(refused.status().isEmpty());
            assertEquals(copied, tab.copiedText());
        }
    }
    @Test void zeroWidthRegexAtEndOfLineHasAVisibleCurrentResult() {
        try (var tab = tab(row('+', 0, "foo"))) {
            tab.select(tab.diffFiles().sourceIndex(0, 0));
            tab.searchOptions(new SearchOptions(false, SearchOptions.MatchMode.REGEX)); query(tab, "$"); next(tab);
            var placed = tab.prepare(BOUNDS, true); var buffer = new CellBuffer(20, 100);
            var theme = new TerminalEditorApp().explorerWidgetTheme(true); placed.paint(new Canvas(buffer), theme, new WidgetState(true, true));
            int y = placed.list.contentBounds().y() + tab.selectedIndex() - placed.list.state().firstVisibleIndex();
            assertEquals(3, tab.searchState.active().start());
            assertEquals(theme.resolveStyle(WidgetThemeKeys.SEARCH_CURRENT_MATCH), buffer.get(y, 17).style());
        }
    }
    @Test void commonSearchControlsReceiveKeyboardFocusAndActions() {
        try (var tab = tab(row(' ', 0, "foo FOO foobar"))) {
            query(tab, "foo"); var placed = tab.prepare(BOUNDS, true);
            tab.searchFocus.focus(placed.search.focusScope(), SearchFocus.CASE);
            placed.handle(KeyStroke.of(KeyStroke.Key.SPACE), focus(BOUNDS));
            assertEquals(2, tab.searchState.hits().size());
            tab.searchFocus.focus(placed.search.focusScope(), SearchFocus.WORD);
            placed.handle(KeyStroke.of(KeyStroke.Key.SPACE), focus(BOUNDS));
            assertEquals(1, tab.searchState.hits().size());
            tab.searchFocus.focus(placed.search.focusScope(), SearchFocus.FIND);
            placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), focus(BOUNDS));
            assertEquals("foo", tab.copiedText()); assertFalse(tab.queryFocused);
        }
    }
}
