package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.ToolPalette;
import dev.tuink.tui.flow.PalettePreferences;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class NotesSidebarStateTest {
    @Test void changingModeKeepsIndependentLayoutsQueriesAndContextLifetime() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        ui.project.open(Path.of("/notes")); long generation = ui.project.generation();
        sidebar.visible = true; sidebar.preferredWidth = 37;
        sidebar.activate(SidebarState.Content.SEARCH); sidebar.search.query.set("ordinary query");
        var ordinary = sidebar.preferences();

        sidebar.notesMode(true); sidebar.preferredWidth = 42;
        sidebar.notes.selectScope(new NotesPanel.Scope(NotesPanel.Group.FAVORITE, ""));
        sidebar.notesSearch.query().set("notes query");
        sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.MOVE_UP));
        sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.TOGGLE));
        sidebar.hintsVisible(SidebarState.Content.FOLDERS, false);
        assertEquals(ordinary, sidebar.preferences(), "Session-only Notes layout does not overwrite ordinary persisted preferences");

        sidebar.notesMode(false);
        assertEquals(37, sidebar.preferredWidth);
        assertEquals(ordinary, sidebar.preferences());
        assertEquals("ordinary query", sidebar.search.query.text());
        assertEquals(SidebarState.Content.FOLDERS, sidebar.order().getFirst());
        assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
        assertTrue(sidebar.hintsVisible(SidebarState.Content.FOLDERS));

        sidebar.notesMode(true);
        assertEquals(42, sidebar.preferredWidth);
        assertEquals(SidebarState.Content.SEARCH, sidebar.order().getFirst());
        assertFalse(sidebar.expanded(SidebarState.Content.SEARCH));
        assertFalse(sidebar.hintsVisible(SidebarState.Content.FOLDERS));
        assertEquals(NotesPanel.Group.FAVORITE, sidebar.notes.scope().group());
        assertEquals("notes query", sidebar.notesSearch.query().text());
        assertEquals(generation, ui.project.generation());
        assertEquals(Path.of("/notes"), ui.project.root());
        sidebar.close();
        assertEquals(generation, ui.project.generation(), "Closing a presentation never retires its project authority");
    }

    @Test void notesModePlacesOnlyGenericNotesControlsAndPaintsItsNamedPalette() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        sidebar.notesMode(true); sidebar.focused = true;
        var bounds = new Rect(0, 0, 100, 34);
        var placed = sidebar.place(sidebar.prepareLayout(bounds), bounds, true);
        assertNotNull(placed.notes()); assertNotNull(placed.notesSearch());
        assertNull(placed.tree()); assertNull(placed.search());
        assertNotNull(placed.notesScope().target("notes").orElseThrow());
        assertFalse(sidebar.canUndo()); assertFalse(sidebar.canRedo()); assertNull(sidebar.selectedEntry());
        var buffer = new CellBuffer(bounds.height(), bounds.width());
        placed.paint(new Canvas(buffer), role -> CellStyle.DEFAULT);
        assertTrue(row(buffer, placed.header(SidebarState.Content.FOLDERS).view().bounds().y()).contains("Notes"));
        assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH), placed.dock().slots().stream().map(slot -> slot.id()).toList());
        sidebar.close();
    }

    @Test void maximizeCollapseAndHintsBelongToTheirModeAndSettingsOnlyUpdateOrdinaryDefaults() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        sidebar.notesMode(true); sidebar.preferredWidth = 41;
        sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.MAXIMIZE));
        sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.TOGGLE_HINTS));
        var preferences = new PalettePreferences(52, 9, 16, false, true, true,
            PalettePreferences.Maximized.FILES, true, false, false);
        sidebar.defaults(preferences);
        assertEquals(41, sidebar.preferredWidth);
        assertEquals(SidebarState.Content.SEARCH, sidebar.maximized);
        assertFalse(sidebar.hintsVisible(SidebarState.Content.SEARCH));
        assertEquals(preferences, sidebar.preferences());
        sidebar.notesMode(false);
        assertEquals(52, sidebar.preferredWidth);
        assertEquals(SidebarState.Content.FOLDERS, sidebar.maximized);
        assertFalse(sidebar.expanded(SidebarState.Content.FOLDERS));
        assertEquals(SidebarState.Content.SEARCH, sidebar.order().getFirst());
        sidebar.notesMode(true);
        assertEquals(41, sidebar.preferredWidth);
        assertEquals(SidebarState.Content.SEARCH, sidebar.maximized);
        sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.MAXIMIZE));
        assertNull(sidebar.maximized); assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
        sidebar.close();
    }

    @Test void aNarrowTerminalHidesTheDockWithoutLosingNotesStateOrPreferences() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        var preferences = sidebar.preferences();
        sidebar.notesMode(true); sidebar.preferredWidth = 39;
        sidebar.notes.selectScope(new NotesPanel.Scope(NotesPanel.Group.TAGS, "Work/Java"));
        assertNull(sidebar.place(sidebar.prepareLayout(new Rect(0, 0, 30, 8)), new Rect(0, 0, 30, 8), true));
        assertEquals(39, sidebar.preferredWidth);
        assertEquals("Work/Java", sidebar.notes.scope().tag());
        assertEquals(preferences, sidebar.preferences());
        var full = new Rect(0, 0, 100, 34);
        assertNotNull(sidebar.place(sidebar.prepareLayout(full), full, true).notes());
        sidebar.close();
    }

    private static ToolPalette.Change change(ToolPalette.Action action) { return new ToolPalette.Change(action, ToolPalette.State.initial(), 0, 0); }
    private static String row(CellBuffer buffer, int row) {
        StringBuilder result = new StringBuilder();
        for (int column = 0; column < buffer.cols(); column++) result.append(buffer.get(row, column).grapheme());
        return result.toString();
    }
}
