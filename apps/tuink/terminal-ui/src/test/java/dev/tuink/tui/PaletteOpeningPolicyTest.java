package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.widget.ToolPalette;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaletteOpeningPolicyTest {
    @TempDir Path directory;
    @Test void discoveryChangesAvailabilityWithoutShowingTheDockOrEmptyFileTools() {
        try (var sidebar = new UiSessionState().sidebar) {
            assertTrue(sidebar.order().isEmpty());
            sidebar.gitAvailable(true); sidebar.historyAvailable(true); sidebar.notesMode(true); sidebar.notesAutomatic(true);
            assertEquals(5, sidebar.order().size()); assertFalse(sidebar.available(SidebarState.Content.FOLDERS));
            assertFalse(sidebar.available(SidebarState.Content.SEARCH)); assertFalse(sidebar.visible); assertFalse(sidebar.focused);
            assertNull(sidebar.prepareLayout(new Rect(0, 0, 100, 24)));
            assertFalse(sidebar.expanded(SidebarState.Content.GIT_BRANCHES)); assertFalse(sidebar.expanded(SidebarState.Content.NOTE_SEARCH));
        }
    }
    @Test void anUnavailableSavedMaximumDoesNotHideTheApplicableFileTools() {
        var original = new UiSessionState(); original.project.open(directory);
        try (var sidebar = original.sidebar; var restored = new UiSessionState().sidebar) {
            sidebar.activate(SidebarState.Content.FOLDERS); sidebar.adopt(SidebarState.Content.FOLDERS, change(ToolPalette.Action.MAXIMIZE));
            var preferences = sidebar.preferences(); restored.defaults(preferences);
            restored.gitAvailable(true); restored.historyAvailable(true);
            var bounds = new Rect(0, 0, 100, 30); var placed = restored.place(restored.prepareLayout(bounds), bounds, true);
            assertNotNull(placed); assertNull(placed.header(SidebarState.Content.FOLDERS));
            assertNotNull(placed.header(SidebarState.Content.GIT)); assertNotNull(placed.header(SidebarState.Content.GIT_BRANCHES));
            assertEquals(3, placed.dock().slots().size()); assertEquals(preferences.maximized(), restored.preferences().maximized());
        }
    }
    @Test void everyPalettesLayoutSurvivesRestorationAndTemporaryUnavailability() {
        var ui = new UiSessionState(); ui.project.open(directory);
        var next = new UiSessionState(); next.project.open(directory);
        try (var sidebar = ui.sidebar; var restored = next.sidebar) {
            sidebar.gitAvailable(true); sidebar.historyAvailable(true); sidebar.notesMode(true);
            sidebar.activate(SidebarState.Content.GIT_BRANCHES);
            sidebar.adopt(SidebarState.Content.GIT_BRANCHES, change(ToolPalette.Action.TOGGLE_HINTS));
            var bounds = new Rect(0, 0, 120, 72); var placed = sidebar.place(sidebar.prepareLayout(bounds), bounds, true);
            var divider = placed.heights().stream().filter(value -> value.after() == SidebarState.Content.GIT_BRANCHES).findFirst().orElseThrow();
            sidebar.resizeHeight(divider, new dev.tuiframe.widget.Splitter.StateChanged(divider.split().firstExtent() + 2, dev.tuiframe.widget.Splitter.State.initial()));
            sidebar.adopt(SidebarState.Content.GIT_BRANCHES, change(ToolPalette.Action.MOVE_UP));
            sidebar.adopt(SidebarState.Content.GIT_BRANCHES, change(ToolPalette.Action.MAXIMIZE));
            var saved = sidebar.preferences(); restored.defaults(saved);
            restored.gitAvailable(true); restored.historyAvailable(true); restored.notesMode(true);
            assertEquals(saved, restored.preferences()); assertEquals(sidebar.order(), restored.order());
            assertEquals(SidebarState.Content.GIT_BRANCHES, restored.content); assertFalse(restored.hintsVisible(SidebarState.Content.GIT_BRANCHES));
            restored.gitAvailable(false); restored.historyAvailable(false); restored.notesMode(false); next.project.close();
            assertTrue(restored.order().isEmpty()); assertEquals(saved, restored.preferences());
            next.project.open(directory); restored.gitAvailable(true); restored.historyAvailable(true); restored.notesMode(true);
            assertEquals(saved, restored.preferences());
        }
    }
    @Test void automaticNotesExpansionIsOnlyAFallbackForTheOverview() {
        try (var sidebar = new UiSessionState().sidebar) {
            sidebar.notesMode(true); sidebar.notesAutomatic(false);
            assertFalse(sidebar.visible); assertFalse(sidebar.expanded(SidebarState.Content.NOTES));
            assertFalse(sidebar.expanded(SidebarState.Content.NOTE_SEARCH));
            assertEquals(List.of(SidebarState.Content.NOTES, SidebarState.Content.NOTE_SEARCH), sidebar.order());
            sidebar.activate(SidebarState.Content.NOTES); sidebar.notesAutomatic(false);
            assertTrue(sidebar.expanded(SidebarState.Content.NOTES));
            sidebar.adopt(SidebarState.Content.NOTES, change(ToolPalette.Action.TOGGLE)); sidebar.notesAutomatic(true);
            assertFalse(sidebar.expanded(SidebarState.Content.NOTES));
        }
    }
    private static ToolPalette.Change change(ToolPalette.Action action) { return new ToolPalette.Change(action, ToolPalette.State.initial(), 0, 0); }
}
