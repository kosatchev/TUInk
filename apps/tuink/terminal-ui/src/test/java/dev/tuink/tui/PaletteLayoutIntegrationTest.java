package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.widget.Splitter;
import dev.tuiframe.widget.ToolPalette;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.PalettePreferences;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaletteLayoutIntegrationTest {
    @TempDir Path root;

    @Test void singleLayoutSwitchesByHeaderAndCommandAndRetainsTheMultiplePaletteLayout() throws Exception {
        try (var window = new EditorWindowFixture(root, false, List.of("needle source"))) {
            window.resize(64, 120); window.controller.openFolder(root);
            window.command(TuinkCommand.PROJECT_SEARCH_OPEN); window.event(new TextInput("needle"));
            var sidebar = window.ui.sidebar; var source = window.active();
            long revision = source.tabSession().model().revision();
            var weights = sidebar.preferences();
            window.command(TuinkCommand.VIEW_PALETTES_SINGLE);
            assertEquals(PalettePreferences.Layout.SINGLE, sidebar.layout());
            assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
            assertFalse(sidebar.expanded(SidebarState.Content.FOLDERS));
            assertTrue(sidebar.placement.dock().slot(SidebarState.Content.FOLDERS).body().isEmpty());
            var files = sidebar.placement.header(SidebarState.Content.FOLDERS).view().bounds();
            window.pointer(PointerEvent.Kind.PRESS, files.y(), files.x());
            window.pointer(PointerEvent.Kind.RELEASE, files.y(), files.x());
            assertTrue(sidebar.expanded(SidebarState.Content.FOLDERS)); assertFalse(sidebar.expanded(SidebarState.Content.SEARCH));
            assertEquals("needle", sidebar.search.query.text());
            window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
            assertFalse(sidebar.expanded(SidebarState.Content.FOLDERS)); assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
            window.command(TuinkCommand.VIEW_PALETTES_CUSTOM);
            assertTrue(sidebar.expanded(SidebarState.Content.FOLDERS)); assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
            assertEquals(weights.filesHeight(), sidebar.preferences().filesHeight());
            assertEquals(weights.searchHeight(), sidebar.preferences().searchHeight());
            assertEquals(weights.contextual(), sidebar.preferences().contextual());
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals(List.of("needle source"), source.tabSession().model().snapshotLines());
        }
    }

    @Test void equalLayoutDividesAllSevenPalettesAndDoesNotAllowHeightChanges() {
        var ui = new UiSessionState(); ui.project.open(root);
        try (var sidebar = ui.sidebar) {
            sidebar.notesMode(true); sidebar.gitAvailable(true); sidebar.historyAvailable(true);
            for (var id : sidebar.order()) sidebar.activate(id);
            var custom = place(sidebar, 180);
            var divider = custom.heights().getFirst(); var before = sidebar.preferences();
            sidebar.layout(PalettePreferences.Layout.EQUAL);
            var equal = place(sidebar, 180);
            var heights = equal.dock().slots().stream().mapToInt(slot -> slot.body().height()).summaryStatistics();
            assertEquals(7, heights.getCount()); assertTrue(heights.getMin() > 0);
            assertTrue(heights.getMax() - heights.getMin() <= 1);
            assertTrue(equal.heights().isEmpty());
            sidebar.resizeHeight(divider, new Splitter.StateChanged(divider.split().firstExtent() + 4, Splitter.State.initial()));
            sidebar.layout(PalettePreferences.Layout.CUSTOM);
            assertEquals(before, sidebar.preferences());
            assertEquals(custom.dock().slots(), place(sidebar, 180).dock().slots());
        }
    }

    @Test void resizingCustomLayoutRetainsOtherPalettesAndProportionsAcrossTerminalSizes() {
        var ui = new UiSessionState(); ui.project.open(root);
        try (var sidebar = ui.sidebar) {
            sidebar.gitAvailable(true); sidebar.activate(SidebarState.Content.SEARCH); sidebar.activate(SidebarState.Content.GIT);
            var before = place(sidebar, 90);
            var divider = before.heights().getFirst();
            int first = before.dock().slot(divider.before()).body().height();
            int second = before.dock().slot(divider.after()).body().height();
            int git = before.dock().slot(SidebarState.Content.GIT).body().height();
            sidebar.resizeHeight(divider, new Splitter.StateChanged(divider.split().firstExtent() + 3, Splitter.State.initial()));
            var resized = place(sidebar, 90);
            assertEquals(first + 3, resized.dock().slot(divider.before()).body().height());
            assertEquals(second - 3, resized.dock().slot(divider.after()).body().height());
            assertEquals(git, resized.dock().slot(SidebarState.Content.GIT).body().height());
            var saved = sidebar.preferences();
            assertEquals(10_000, saved.filesHeight() + saved.searchHeight() + saved.contextual().stream().mapToInt(PalettePreferences.ContextPalette::height).sum());
            var large = place(sidebar, 170);
            double total = resized.dock().slots().stream().mapToInt(slot -> slot.body().height()).sum();
            double bigger = large.dock().slots().stream().mapToInt(slot -> slot.body().height()).sum();
            for (var slot : resized.dock().slots()) if (!slot.body().isEmpty())
                assertEquals(slot.body().height() / total, large.dock().slot(slot.id()).body().height() / bigger, 1.0 / total);
            assertEquals(resized.dock().slots(), place(sidebar, 90).dock().slots()); assertEquals(saved, sidebar.preferences());
        }
    }

    @Test void singleSelectionAndCollapsedStateSurviveRestorationAndMissingCapabilities() {
        var ui = new UiSessionState(); var next = new UiSessionState();
        ui.project.open(root); next.project.open(root);
        try (var sidebar = ui.sidebar; var restored = next.sidebar) {
            sidebar.gitAvailable(true); sidebar.layout(PalettePreferences.Layout.SINGLE);
            sidebar.activate(SidebarState.Content.GIT_BRANCHES);
            var saved = sidebar.preferences(); restored.defaults(saved);
            assertFalse(restored.expanded(SidebarState.Content.GIT_BRANCHES));
            restored.gitAvailable(true);
            assertTrue(restored.expanded(SidebarState.Content.GIT_BRANCHES)); assertFalse(restored.expanded(SidebarState.Content.FOLDERS));
            assertEquals(saved, restored.preferences());
            restored.adopt(SidebarState.Content.GIT_BRANCHES, change(ToolPalette.Action.TOGGLE));
            assertTrue(restored.order().stream().noneMatch(restored::expanded));
            restored.layout(PalettePreferences.Layout.CUSTOM);
            assertTrue(restored.expanded(SidebarState.Content.FOLDERS));
        }
    }

    @Test void selectingALayoutCancelsADividerDragAndRestoresAUserMaximum() throws Exception {
        try (var window = new EditorWindowFixture(root, false, List.of("source"))) {
            window.resize(64, 120); window.controller.openFolder(root); window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
            var sidebar = window.ui.sidebar; var cursor = window.active().state().getCursor();
            var divider = sidebar.placement.heights().getFirst().view().bounds();
            window.pointer(PointerEvent.Kind.PRESS, divider.y(), divider.x() + 2);
            assertTrue(sidebar.heightStates.values().stream().anyMatch(Splitter.State::dragging));
            window.command(TuinkCommand.VIEW_PALETTES_EQUAL);
            assertTrue(sidebar.heightStates.isEmpty());
            var preferences = sidebar.preferences();
            window.pointer(PointerEvent.Kind.DRAG, divider.y() + 4, divider.x() + 2);
            window.pointer(PointerEvent.Kind.RELEASE, divider.y() + 4, divider.x() + 2);
            assertEquals(preferences, sidebar.preferences());
            sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.MAXIMIZE)); window.frame();
            assertNotNull(sidebar.maximized);
            window.command(TuinkCommand.VIEW_PALETTES_CUSTOM);
            assertNull(sidebar.maximized); assertNotNull(sidebar.placement.header(SidebarState.Content.FOLDERS));
            assertEquals(cursor, window.active().state().getCursor()); assertFalse(window.active().state().isDirty());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.VIEW_PALETTES_SINGLE);
            assertFalse(sidebar.focused, "changing layout must retain document focus");
        }
    }

    private static SidebarState.Placement place(SidebarState sidebar, int height) {
        var bounds = new Rect(0, 0, 120, height);
        return sidebar.place(sidebar.prepareLayout(bounds), bounds, true);
    }
    private static ToolPalette.Change change(ToolPalette.Action action) {
        return new ToolPalette.Change(action, ToolPalette.State.initial(), 0, 0);
    }
}
