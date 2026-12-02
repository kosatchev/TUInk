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
    @Test void capabilityChangesKeepIndependentQueriesLayoutsAndProjectLifetime() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        ui.project.open(Path.of("/notes")); long generation = ui.project.generation();
        sidebar.visible = true; sidebar.preferredWidth = 37;
        sidebar.activate(SidebarState.Content.SEARCH); sidebar.search.query.set("ordinary query");
        var ordinary = sidebar.preferences();
        sidebar.notesMode(true);
        sidebar.notes.selectScope(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""));
        sidebar.notesSearch.query().set("notes query");
        sidebar.adopt(SidebarState.Content.NOTE_SEARCH, change(ToolPalette.Action.MOVE_UP));
        sidebar.adopt(SidebarState.Content.NOTE_SEARCH, change(ToolPalette.Action.TOGGLE));
        sidebar.hintsVisible(SidebarState.Content.NOTES, false);
        var combinedPreferences = sidebar.preferences();
        assertEquals(ordinary.filesHeight(), combinedPreferences.filesHeight());
        assertEquals(ordinary.searchExpanded(), combinedPreferences.searchExpanded());
        assertEquals(ordinary.filesHints(), combinedPreferences.filesHints());
        var combined = sidebar.order();
        sidebar.notesMode(false);
        assertEquals(37, sidebar.preferredWidth);
        assertEquals(combinedPreferences, sidebar.preferences());
        assertEquals("ordinary query", sidebar.search.query.text());
        assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH), sidebar.order());
        sidebar.notesMode(true);
        assertEquals(combined, sidebar.order());
        assertTrue(sidebar.expanded(SidebarState.Content.NOTE_SEARCH));
        assertFalse(sidebar.hintsVisible(SidebarState.Content.NOTES));
        assertTrue(sidebar.hintsVisible(SidebarState.Content.FOLDERS));
        assertEquals(dev.tuink.notes.NoteGroups.Group.FAVORITE, sidebar.notes.scope().group());
        assertEquals("notes query", sidebar.notesSearch.query().text());
        assertEquals(generation, ui.project.generation()); assertEquals(Path.of("/notes"), ui.project.root());
        sidebar.close(); assertEquals(generation, ui.project.generation());
    }

    @Test void notesAndFilesHaveDistinctHeadersControlsAndFocus() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        ui.project.open(Path.of("/notes")); sidebar.notesMode(true);
        sidebar.activate(SidebarState.Content.NOTE_SEARCH); sidebar.activate(SidebarState.Content.NOTES);
        var bounds = new Rect(0, 0, 100, 64);
        var placed = sidebar.place(sidebar.prepareLayout(bounds), bounds, true);
        assertNotNull(placed.notes()); assertNotNull(placed.notesSearch());
        assertNotNull(placed.notesScope().target("notes").orElseThrow());
        assertFalse(sidebar.canUndo()); assertFalse(sidebar.canRedo()); assertNull(sidebar.selectedEntry());
        var buffer = new CellBuffer(bounds.height(), bounds.width());
        placed.paint(new Canvas(buffer), role -> CellStyle.DEFAULT);
        assertTrue(row(buffer, placed.header(SidebarState.Content.NOTES).view().bounds().y()).contains("Notes"));
        assertTrue(row(buffer, placed.header(SidebarState.Content.FOLDERS).view().bounds().y()).contains("Files"));
        assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH,
            SidebarState.Content.NOTES, SidebarState.Content.NOTE_SEARCH),
            placed.dock().slots().stream().map(slot -> slot.id()).toList());
        sidebar.close();
    }

    @Test void loadingASavedLayoutAppliesEveryPalettesControls() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        sidebar.notesMode(true);
        sidebar.adopt(SidebarState.Content.NOTE_SEARCH, change(ToolPalette.Action.TOGGLE_HINTS));
        sidebar.adopt(SidebarState.Content.NOTES, change(ToolPalette.Action.TOGGLE));
        var preferences = new PalettePreferences(52, 9, 16, false, true, true,
            PalettePreferences.Maximized.FILES, true, false, false, PalettePreferences.defaultContextual(), PalettePreferences.defaultOrder(true), PalettePreferences.Layout.CUSTOM, PalettePreferences.Id.FILES);
        sidebar.defaults(preferences);
        assertEquals(52, sidebar.preferredWidth);
        assertEquals(SidebarState.Content.FOLDERS, sidebar.maximized);
        assertTrue(sidebar.hintsVisible(SidebarState.Content.NOTE_SEARCH));
        assertTrue(sidebar.expanded(SidebarState.Content.NOTES));
        assertEquals(preferences, sidebar.preferences());
        sidebar.notesMode(false); sidebar.notesMode(true);
        assertEquals(52, sidebar.preferredWidth); assertEquals(preferences, sidebar.preferences());
        assertTrue(sidebar.hintsVisible(SidebarState.Content.NOTE_SEARCH));
        assertTrue(sidebar.expanded(SidebarState.Content.NOTES));
        sidebar.close();
    }

    @Test void aNarrowTerminalHidesTheDockWithoutLosingNotesStateOrSharedWidth() {
        var ui = new UiSessionState(); var sidebar = ui.sidebar;
        sidebar.notesMode(true); sidebar.preferredWidth = 39;
        sidebar.activate(SidebarState.Content.NOTES);
        var preferences = sidebar.preferences();
        sidebar.notes.selectScope(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work/Java"));
        assertNull(sidebar.place(sidebar.prepareLayout(new Rect(0, 0, 30, 8)), new Rect(0, 0, 30, 8), true));
        assertEquals(39, sidebar.preferredWidth); assertEquals("Work/Java", sidebar.notes.scope().tag());
        assertEquals(preferences, sidebar.preferences());
        var full = new Rect(0, 0, 100, 64);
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
