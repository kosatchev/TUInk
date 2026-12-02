package dev.tuink.tui;

import dev.tuink.workbench.notes.NotesSearchController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.WidgetThemeKeys;
import dev.tuink.notes.NotesSearch;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class NotesSearchPanelTest {
    private static final Rect BOUNDS = new Rect(0, 0, 80, 18);

    @Test void formHasOnlyNotesControlsAndRoutesTypingCaseAndImmediateSearch() {
        var panel = new NotesSearchPanel();
        panel.update(state(1, List.of()));
        var placed = panel.place(BOUNDS, true, true);
        assertEquals(Set.of(NotesSearchPanel.Target.QUERY, NotesSearchPanel.Target.SCOPE, NotesSearchPanel.Target.CASE,
            NotesSearchPanel.Target.MODE_STRICT, NotesSearchPanel.Target.MODE_WILDCARD, NotesSearchPanel.Target.MODE_REGEX,
            NotesSearchPanel.Target.WORD, NotesSearchPanel.Target.FIND, NotesSearchPanel.Target.RESULTS),
            placed.scope().targets().stream().map(target -> target.id()).collect(Collectors.toSet()));
        assertEquals(NotesSearchPanel.Kind.CHANGED, placed.handle(new TextInput("y"), null, this).kind());
        assertTrue(panel.query().text().contains("y"));
        assertEquals(NotesSearchPanel.Kind.REQUEST, panel.place(BOUNDS, true, true)
            .handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this).kind());
        placed = panel.place(BOUNDS, true, true);
        panel.focus.focus(placed.scope(), NotesSearchPanel.Target.CASE);
        assertEquals(NotesSearchPanel.Kind.CHANGED, placed.handle(KeyStroke.of(KeyStroke.Key.SPACE), null, this).kind());
        assertTrue(panel.caseSensitive());
    }

    @Test void scopeIsANoneditableDropdownAndRetainsAnEmptySelectedTag() {
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of()));
        panel.scopes(List.of("Work/Java", "Java", "Java"));
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.SCOPE);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertTrue(panel.place(BOUNDS, true, true).popupOpen());
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), null, this);
        var action = panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertEquals(NotesSearchPanel.Kind.SCOPE, action.kind());
        assertEquals(dev.tuink.notes.NoteGroups.Group.FAVORITE, action.scope().group());
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "")), action.scopes());
        assertTrue(panel.place(BOUNDS, true, true).popupOpen());
        assertEquals("x", panel.query().text());
        panel.scope(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Missing/Tag"));
        assertEquals("Missing/Tag", panel.scope().tag());
        assertDoesNotThrow(() -> panel.place(BOUNDS, true, true));
    }

    @Test void multipleCheckboxesStayOpenAndActionsOwnTheirImmutableSelectionSnapshot() {
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of()));
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.SCOPE);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), null, this);
        var favorite = panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.SPACE), null, this);
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), null, this);
        var tags = panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertTrue(panel.place(BOUNDS, true, true).popupOpen());
        var favoriteScope = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
        var tagsScope = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "");
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), favoriteScope), favorite.scopes());
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), favoriteScope, tagsScope), tags.scopes());
        assertThrows(UnsupportedOperationException.class, () -> favorite.scopes().clear());
        panel.scope(dev.tuink.notes.NoteGroups.Scope.all());
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all()), panel.selectedScopes(), "Overview selection explicitly resets multiple areas");
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), favoriteScope), favorite.scopes());
        panel.selectScopes(Set.of());
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_LEFT), null, this);
        assertFalse(panel.place(BOUNDS, true, true).popupOpen());
        var cells = new CellBuffer(BOUNDS.height(), BOUNDS.width());
        panel.place(BOUNDS, true, true).paint(new Canvas(cells), role -> CellStyle.DEFAULT);
        assertTrue(screenRow(cells, 1).contains("No areas"));
    }

    @Test void mouseCheckboxesToggleWithoutClosingAndOutsideClickDismissesWithoutSearchingOrOpeningAResult() {
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of()));
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.SCOPE);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        var popup = panel.place(BOUNDS, true, true).selector().popupBounds();
        var favorite = panel.place(BOUNDS, true, true).handle(press(popup.y() + 1, popup.x() + 2), null, this);
        var trash = panel.place(BOUNDS, true, true).handle(press(popup.y() + 3, popup.x() + 2), null, this);
        assertEquals(NotesSearchPanel.Kind.SCOPE, favorite.kind()); assertEquals(NotesSearchPanel.Kind.SCOPE, trash.kind());
        assertEquals(3, panel.selectedScopes().size()); assertTrue(panel.place(BOUNDS, true, true).popupOpen());
        assertEquals(NotesSearchPanel.Kind.NONE, panel.place(BOUNDS, true, true).handle(press(0, 0), null, this).kind());
        assertFalse(panel.place(BOUNDS, true, true).popupOpen());
        assertEquals(NotesSearchPanel.Target.SCOPE, panel.focus.focused().orElseThrow(), "The closing press does not activate the underlying query field");
        assertEquals("x", panel.query().text());
    }

    @Test void catalogAndResultRefreshPreserveMultipleAreasAndTheOpenTagPopup() {
        var panel = new NotesSearchPanel(); panel.scopes(List.of("Work/Java", "Personal")); panel.update(state(1, List.of()));
        var java = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work/Java");
        var favorite = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
        panel.selectScopes(Set.of(java, favorite));
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.SCOPE);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.END), null, this);
        panel.scopes(List.of("New/Tag", "Personal"));
        for (int frame = 2; frame <= 4; frame++) {
            panel.update(state(frame, List.of()));
            assertTrue(panel.place(BOUNDS, true, true).popupOpen());
            assertEquals(Set.of(java, favorite), panel.selectedScopes());
        }
        // The selected disappearing tag remains an explicit empty area, and its highlight survives.
        var toggled = panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.SPACE), null, this);
        assertEquals(Set.of(favorite), toggled.scopes()); assertTrue(panel.place(BOUNDS, true, true).popupOpen());
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ESCAPE), null, this);
        assertFalse(panel.place(BOUNDS, true, true).popupOpen());
        panel.scope(favorite); assertEquals(Set.of(favorite), panel.selectedScopes());
    }

    @Test void disabledOrUnfocusedPanelsDismissThePopupWithoutLosingTheSelectionAndNarrowLayoutsPaintSafely() {
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of()));
        var selected = Set.of(dev.tuink.notes.NoteGroups.Scope.all(), new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TRASH, ""));
        panel.selectScopes(selected);
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.SCOPE);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertFalse(panel.place(BOUNDS, true, false).popupOpen()); assertEquals(selected, panel.selectedScopes());
        for (int width = 0; width <= 12; width++) {
            var narrow = panel.place(new Rect(0, 0, width, 7), true, true);
            var cells = new CellBuffer(7, Math.max(1, width));
            assertDoesNotThrow(() -> narrow.paint(new Canvas(cells), role -> CellStyle.DEFAULT));
        }
        var legacy = new NotesSearchPanel.Action(NotesSearchPanel.Kind.SCOPE, dev.tuink.notes.NoteGroups.Scope.all(), null, 1);
        assertEquals(Set.of(dev.tuink.notes.NoteGroups.Scope.all()), legacy.scopes());
    }

    @Test void nestedTagScopesIncludeRealParentBranchesWithoutTheMissingTagBadge() {
        var panel = new NotesSearchPanel(); panel.scopes(List.of("Work/Java/JVM"));
        panel.scope(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work/Java"));
        var buffer = new CellBuffer(BOUNDS.height(), BOUNDS.width());
        panel.place(BOUNDS, true, true).paint(new Canvas(buffer), role -> CellStyle.DEFAULT);
        StringBuilder row = new StringBuilder();
        for (int column = 0; column < buffer.cols(); column++) row.append(buffer.get(1, column).grapheme());
        assertTrue(row.toString().contains("Work/Java")); assertFalse(row.toString().contains("(0)"));
    }

    @Test void oneResultGroupContainsTitleAndBodyHitsAndReturnsItsExactFrameTicket() {
        Object version = new Object();
        var title = new NotesSearch.Hit("a", version, NotesSearch.Kind.TITLE, 0, 1, "x title", 0, 30);
        var body = new NotesSearch.Hit("a", version, NotesSearch.Kind.BODY, 30, 31, "x body", 30, 30);
        var panel = new NotesSearchPanel(); panel.titles(Map.of("a", "Named note"));
        panel.update(state(7, List.of(title, body)));
        var placed = panel.place(BOUNDS, true, true);
        assertEquals(1, placed.rows().stream().filter(row -> row.hit() == null).count());
        assertTrue(placed.rows().get(0).text().contains("Named note"));
        panel.focus.focus(placed.scope(), NotesSearchPanel.Target.RESULTS);
        placed.handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), null, this);
        var oldFrame = panel.place(BOUNDS, true, true);
        panel.update(state(8, List.of(title, body)));
        var action = oldFrame.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertEquals(NotesSearchPanel.Kind.OPEN_HIT, action.kind());
        assertSame(title, action.hit());
        assertEquals(7, action.generation(), "The owner can reject a hit from an older prepared frame");
    }

    @Test void bodyHighlightUsesFullSourceOffsetsAndKeepsWideUnicodeGraphemesIntact() {
        var hit = new NotesSearch.Hit("a", new Object(), NotesSearch.Kind.BODY, 101, 103, "a😀e\u0301z", 100, 100);
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of(hit)));
        var placed = panel.place(BOUNDS, true, true);
        var buffer = new CellBuffer(BOUNDS.height(), BOUNDS.width());
        var highlight = CellStyle.DEFAULT.inverted();
        placed.paint(new Canvas(buffer), role -> role.equals(WidgetThemeKeys.SEARCH_MATCH)
            || role.equals(WidgetThemeKeys.SEARCH_CURRENT_MATCH) ? highlight : CellStyle.DEFAULT);
        int row = placed.list().contentBounds().y() + 1;
        int column = placed.list().contentBounds().x() + placed.rows().get(1).prefixLength() + 1;
        assertEquals("😀", buffer.get(row, column).grapheme());
        assertEquals(highlight, buffer.get(row, column).style());
        assertTrue(buffer.get(row, column + 1).continuation());
        assertEquals("e\u0301", buffer.get(row, column + 2).grapheme());
    }

    @Test void anOldResultsPlacementSurvivesShrinkingRowsAndKeepsItsCapturedHitAndTicket() {
        var first = new NotesSearch.Hit("a", new Object(), NotesSearch.Kind.TITLE, 0, 1, "x first", 0, 20);
        var last = new NotesSearch.Hit("b", new Object(), NotesSearch.Kind.BODY, 20, 21, "x last", 20, 20);
        var panel = new NotesSearchPanel(); panel.update(state(7, List.of(first, last)));
        var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.RESULTS);
        placed.handle(KeyStroke.of(KeyStroke.Key.END), null, this);
        var oldFrame = panel.place(BOUNDS, true, true);
        panel.update(state(8, List.of()));
        var action = assertDoesNotThrow(() -> oldFrame.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this));
        assertEquals(NotesSearchPanel.Kind.OPEN_HIT, action.kind()); assertSame(last, action.hit()); assertEquals(7, action.generation());
        var cells = new CellBuffer(BOUNDS.height(), BOUNDS.width());
        assertDoesNotThrow(() -> oldFrame.paint(new Canvas(cells), role -> CellStyle.DEFAULT));
        var current = panel.place(BOUNDS, true, true);
        assertTrue(current.rows().isEmpty()); assertEquals(-1, current.list().state().selectedIndex());
    }

    @Test void reorderedOrGrowingResultsCannotRetargetAnOldPlacementToADifferentRow() {
        var first = new NotesSearch.Hit("a", new Object(), NotesSearch.Kind.TITLE, 0, 1, "x first", 0, 20);
        var last = new NotesSearch.Hit("b", new Object(), NotesSearch.Kind.BODY, 20, 21, "x last", 20, 20);
        var added = new NotesSearch.Hit("a", first.version(), NotesSearch.Kind.BODY, 20, 21, "x added", 20, 20);
        for (boolean growing : new boolean[] {false, true}) {
            var panel = new NotesSearchPanel(); panel.update(state(7, List.of(first, last)));
            var placed = panel.place(BOUNDS, true, true); panel.focus.focus(placed.scope(), NotesSearchPanel.Target.RESULTS);
            placed.handle(KeyStroke.of(KeyStroke.Key.END), null, this);
            var oldFrame = panel.place(BOUNDS, true, true);
            panel.update(state(growing ? 7 : 8, growing ? List.of(first, last, added) : List.of(last, first)));
            var action = oldFrame.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
            assertEquals(NotesSearchPanel.Kind.OPEN_HIT, action.kind()); assertSame(last, action.hit()); assertEquals(7, action.generation());
            assertEquals(growing ? 5 : 4, panel.place(BOUNDS, true, true).rows().size(), "A stale group index must not collapse a newly arranged group");
        }
    }

    @Test void rejectedInputAndIncompleteSearchAreVisibleWithoutChangingTheQuery() {
        var panel = new NotesSearchPanel(); panel.update(state(1, List.of()));
        panel.place(BOUNDS, true, true).handle(new TextInput("z".repeat(4097)), null, this);
        assertEquals("x", panel.query().text());
        panel.update(state(1, List.of()));
        assertTrue(panel.status().contains("4096"));
        panel = new NotesSearchPanel();
        var finished = new NotesSearch.Finished(NotesSearch.Outcome.PARTIAL, 2, 1, 1, 1, "one unreadable note");
        panel.update(new NotesSearchController.State("x", false, 1, 1, 1, false, false, false, List.of(),
            List.of(new NotesSearch.Issue("unreadable", "denied")), new NotesSearch.Progress(2, 1, 1, 1), finished, null));
        assertEquals(ProjectSearchPresentation.State.PARTIAL, panel.searchStatus().state());
        assertEquals(1, panel.skipped);
        var placed = panel.place(BOUNDS, true, true);
        panel.focus.focus(placed.scope(), NotesSearchPanel.Target.ISSUES);
        placed.handle(KeyStroke.of(KeyStroke.Key.ENTER), null, this);
        assertTrue(panel.place(BOUNDS, true, true).rows().get(0).text().contains("denied"));
    }

    @Test void staleCoverageMarksTheSameGroupThroughTheCommonRendererAndClearsAfterRefresh() {
        var hit = new NotesSearch.Hit("a", new Object(), NotesSearch.Kind.BODY, 20, 21, "x body", 20, 20);
        var panel = new NotesSearchPanel(); panel.update(state(7, List.of(hit)));
        var original = panel.groups.get("a").matches.getFirst();
        var terminal = new NotesSearch.Finished(NotesSearch.Outcome.COMPLETE, 1, 1, 1, 0, "");
        panel.update(new NotesSearchController.State("x", false, 8, 7, 2, false, false, true, List.of(hit),
            List.of(), new NotesSearch.Progress(1, 1, 1, 0), terminal, null));
        assertTrue(panel.groups.get("a").stale);
        assertSame(original, panel.groups.get("a").matches.getFirst(), "A coverage-only change must not recreate confirmed matches");
        assertEquals(ProjectSearchPresentation.State.STALE, panel.searchStatus().state());
        var placed = panel.place(BOUNDS, true, true);
        panel.focus.focus(placed.scope(), NotesSearchPanel.Target.RESULTS);
        String group = panel.place(BOUNDS, true, true).shared().resultRows().getFirst().parts().stream()
            .map(ProjectSearchResults.Part::text).collect(Collectors.joining());
        assertTrue(group.contains(" !"), group);
        panel.update(state(9, List.of(hit)));
        assertFalse(panel.groups.get("a").stale);
        group = panel.place(BOUNDS, true, true).shared().resultRows().getFirst().parts().stream()
            .map(ProjectSearchResults.Part::text).collect(Collectors.joining());
        assertFalse(group.contains(" !"), group);
    }

    private static NotesSearchController.State state(long generation, List<NotesSearch.Hit> hits) {
        return new NotesSearchController.State("x", false, generation, generation, 1, false, false, false,
            hits, List.of(), new NotesSearch.Progress(1, hits.isEmpty() ? 0 : 1, hits.size(), 0), null, null);
    }
    private static PointerEvent press(int row, int column) { return new PointerEvent(row, column, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()); }
    private static String screenRow(CellBuffer cells, int row) {
        var text = new StringBuilder();
        for (int column = 0; column < cells.cols(); column++) text.append(cells.get(row, column).grapheme());
        return text.toString();
    }
}
