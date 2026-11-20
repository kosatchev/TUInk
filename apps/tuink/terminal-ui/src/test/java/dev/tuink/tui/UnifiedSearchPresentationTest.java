package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.Cell;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.ListView;
import dev.tuiframe.widget.WidgetThemeKeys;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.search.ProjectSearch;
import dev.tuink.project.search.SearchPreferences;
import dev.tuink.tui.style.UiStyles;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Both providers exercise the same form/input/renderer; only projected coordinates and Scope differ. */
class UnifiedSearchPresentationTest {
    private static final Path ROOT = Path.of("/project");
    private static final Rect BOUNDS = new Rect(0, 0, 72, 20);

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void optionsAndNavigationUseTheSameControlsWithoutMixingProviderSpecificFilters(boolean notes) {
        var panel = results(notes, "needle", 0, 6);
        panel.mode = SearchOptions.MatchMode.REGEX; panel.caseSensitive = true; panel.wholeWord = true;
        var preferences = new SearchPreferences(false, false, false, "build/**", DocumentOpenMode.UTF_8, 32, 123);
        panel.defaults(preferences);
        var placed = panel.place(BOUNDS, true, true, ROOT);
        assertEquals(new SearchOptions(false, SearchOptions.MatchMode.REGEX, true), panel.options());
        assertSame(preferences, panel.preferences);
        assertEquals(notes, placed.scope().target(ProjectSearchPanel.Target.SCOPE).isPresent());
        assertEquals(!notes, placed.scope().target(ProjectSearchPanel.Target.FILTERS).isPresent());
        assertTrue(placed.scope().target(ProjectSearchPanel.Target.WORD).isPresent());
        panel.focus.focus(placed.scope(), ProjectSearchPanel.Target.QUERY);
        placed.handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), null, this);
        assertEquals(ProjectSearchPanel.Target.RESULTS, panel.focus.focused().orElseThrow());
        panel.listState = new ListView.State(0, 0);
        panel.place(BOUNDS, true, true, ROOT).handle(KeyStroke.of(KeyStroke.Key.ARROW_LEFT), null, this);
        assertEquals(1, panel.rows.size());
        panel.place(BOUNDS, true, true, ROOT).handle(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT), null, this);
        assertEquals(2, panel.rows.size());
        var header = panel.place(BOUNDS, true, true, ROOT);
        var hit = header.list().contentBounds();
        header.handle(press(hit.y(), hit.x() + 1), null, this);
        panel.place(BOUNDS, true, true, ROOT).handle(press(hit.y(), hit.x() + 1), null, this);
        assertEquals(1, panel.rows.size(), "A double-click folds a group in either provider");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void longSnippetCentersTheHitAndInactiveSelectionUsesTheSameThemeRules(boolean notes) {
        String text = "before ".repeat(30) + "needle after";
        int start = text.indexOf("needle");
        var panel = results(notes, text, start, start + 6);
        panel.listState = new ListView.State(1, 0);
        for (var selectedTheme : UiStyles.Theme.values()) for (boolean color : List.of(false, true)) {
            var app = new TerminalEditorApp(); app.applyTheme(selectedTheme);
            var theme = app.explorerWidgetTheme(color);
            var inactive = panel.place(new Rect(0, 0, 26, 20), false, true, ROOT);
            var cells = new CellBuffer(20, 26); inactive.paint(new Canvas(cells), theme);
            int y = inactive.list().contentBounds().y() + 1;
            String painted = row(cells, y); int column = painted.indexOf("needle");
            assertTrue(column >= 0, painted);
            var base = theme.resolveStyle(WidgetThemeKeys.LIST_ITEM_SELECTED);
            for (int x = column; x < column + 6; x++) {
                var actual = cells.get(y, x).style();
                assertEquals(base.fg(), actual.fg()); assertEquals(base.bg(), actual.bg());
                assertTrue(actual.underline()); assertFalse(actual.bold());
            }
            var active = panel.place(new Rect(0, 0, 26, 20), true, true, ROOT);
            panel.focus.focus(active.scope(), ProjectSearchPanel.Target.RESULTS);
            active = panel.place(new Rect(0, 0, 26, 20), true, true, ROOT);
            active.paint(new Canvas(cells), theme);
            assertEquals(theme.resolveStyle(WidgetThemeKeys.SEARCH_CURRENT_MATCH), cells.get(y, column).style());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void actionAndStatusRolesRemainSharedForCompletionStopStaleLimitsAndErrors(boolean notes) {
        var panel = results(notes, "needle", 0, 6);
        var app = new TerminalEditorApp(); var theme = app.explorerWidgetTheme(true);
        for (var outcome : ProjectSearch.Outcome.values()) {
            panel.finished = new ProjectSearch.Finished(outcome, 1, 1, outcome == ProjectSearch.Outcome.PARTIAL ? 1 : 0, "failure");
            var status = panel.searchStatus();
            var expected = switch (outcome) {
                case COMPLETE -> WidgetThemeKeys.NOTICE_SUCCESS;
                case FAILED -> WidgetThemeKeys.NOTICE_ERROR;
                default -> WidgetThemeKeys.NOTICE_WARNING;
            };
            assertEquals(expected, status.role());
            var placed = panel.place(BOUNDS, false, true, ROOT);
            var cells = new CellBuffer(20, 72); placed.paint(new Canvas(cells), theme);
            assertEquals(theme.resolveStyle(expected), cells.get(placed.status().getFirst().y(), 1).style());
        }
        panel.finished = null;
        for (boolean busy : List.of(false, true)) {
            panel.pending = busy;
            var placed = panel.place(BOUNDS, false, true, ROOT);
            var button = placed.scope().target(ProjectSearchPanel.Target.FIND).orElseThrow().placement().bounds();
            var cells = new CellBuffer(20, 72); placed.paint(new Canvas(cells), theme);
            assertEquals(theme.resolveStyle(busy ? WidgetThemeKeys.BUTTON_WARNING : WidgetThemeKeys.BUTTON_PRIMARY),
                cells.get(button.y(), button.x()).style());
        }
        panel.pending = false; panel.stale = true;
        assertEquals(ProjectSearchPresentation.State.STALE, panel.searchStatus().state());
        assertTrue(ProjectSearchPresentation.collapsedTitle(panel).contains("outdated"));
        panel.error = "Invalid regular expression: unclosed class";
        assertEquals(ProjectSearchPresentation.State.ERROR, panel.searchStatus().state());
        assertTrue(ProjectSearchPresentation.collapsedTitle(panel).contains("error"));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void everySmallLayoutPaintsWithinBoundsAndOldFramesKeepTheOriginalRange(boolean notes) {
        var panel = results(notes, "needle", 0, 6);
        panel.listState = new ListView.State(1, 0); panel.resultGeneration = 7;
        var old = panel.place(BOUNDS, true, true, ROOT);
        panel.focus.focus(old.scope(), ProjectSearchPanel.Target.RESULTS);
        var original = panel.selectedMatch();
        panel.reset(); panel.resultGeneration = 8;
        assertEquals(ProjectSearchPanel.Kind.OPEN, old.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this));
        assertSame(original, old.openedMatch()); assertEquals(7, old.generation());
        assertTrue(panel.rows.isEmpty());
        for (int width : List.of(0, 1, 12, 24, 47)) for (int height : List.of(0, 1, 5, 7, 16)) {
            var bounds = new Rect(2, 3, width, height);
            var placed = panel.place(bounds, false, true, ROOT);
            var cells = new CellBuffer(24, 64); cells.fill(new Cell("·", CellStyle.DEFAULT));
            placed.paint(new Canvas(cells), role -> null);
            for (int y = 0; y < cells.rows(); y++) for (int x = 0; x < cells.cols(); x++)
                if (!bounds.contains(x, y)) assertEquals("·", cells.get(y, x).grapheme(), bounds.toString());
        }
    }

    private static ProjectSearchPanel results(boolean notes, String text, int from, int to) {
        ProjectSearchPanel panel = notes ? new NotesSearchPanel() : new ProjectSearchPanel();
        panel.query.set("needle");
        var target = new ProjectSearch.Target("note", "dir/note.md", null, null, -1,
            new ProjectSearch.ReadVersion(null, DocumentOpenMode.UTF_8));
        ProjectSearch.Range range = notes ? new ProjectSearch.ProjectionRange(ProjectSearch.ProjectionKind.BODY, from, to, 0, 0)
            : new ProjectSearch.LineRange(0, from, to);
        panel.accept(new ProjectSearch.Matches(List.of(new ProjectSearch.Match(target, range, text, 0))));
        panel.accept(new ProjectSearch.Finished(ProjectSearch.Outcome.COMPLETE, 1, 1, 0, ""));
        return panel;
    }
    private static PointerEvent press(int y, int x) { return new PointerEvent(y, x, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()); }
    private static String row(CellBuffer cells, int y) {
        var text = new StringBuilder();
        for (int x = 0; x < cells.cols(); x++) if (!cells.get(y, x).continuation()) text.append(cells.get(y, x).grapheme());
        return text.toString();
    }
}
