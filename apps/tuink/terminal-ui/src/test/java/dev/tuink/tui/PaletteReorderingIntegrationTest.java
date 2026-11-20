package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerDragPolicy;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaletteReorderingIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void disabledReorderingPreservesClicksAndSizingInFilesAndNotes(boolean notes) throws Exception {
        configure(notes);
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged"))) {
            open(window, notes);
            var sidebar = window.ui.sidebar;
            var order = sidebar.order();
            var cursor = window.active().state().getCursor();
            sidebar.reorderable(false);
            window.frame();
            assertFalse(sidebar.placement.header(SidebarState.Content.SEARCH).view().reorderable());
            drag(window, false);
            assertEquals(order, sidebar.order());
            assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
            assertEquals(-1, sidebar.insertionRow);
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_UP, KeyStroke.Modifier.ALT));
            assertEquals(order, sidebar.order(), "Keyboard and pointer use the same capability");

            var divider = sidebar.placement.heights().getFirst().view().bounds();
            int height = sidebar.placement.dock().slot(SidebarState.Content.FOLDERS).body().height();
            window.pointer(PointerEvent.Kind.PRESS, divider.y(), divider.x() + 3);
            window.pointer(PointerEvent.Kind.DRAG, divider.y() + 1, divider.x() + 3);
            window.pointer(PointerEvent.Kind.RELEASE, divider.y() + 1, divider.x() + 3);
            assertEquals(height + 1, sidebar.placement.dock().slot(SidebarState.Content.FOLDERS).body().height());

            var header = sidebar.placement.header(SidebarState.Content.SEARCH).view().bounds();
            window.pointer(PointerEvent.Kind.PRESS, header.y(), header.x() + 5);
            window.pointer(PointerEvent.Kind.RELEASE, header.y(), header.x() + 5);
            assertFalse(sidebar.expanded(SidebarState.Content.SEARCH), "Disabling movement retains collapse");
            header = sidebar.placement.header(SidebarState.Content.SEARCH).view().bounds();
            window.pointer(PointerEvent.Kind.PRESS, header.y(), header.x() + 5);
            window.pointer(PointerEvent.Kind.RELEASE, header.y(), header.x() + 5);
            assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));

            sidebar.reorderable(true);
            window.frame();
            drag(window, true);
            assertEquals(SidebarState.Content.SEARCH, sidebar.order().getFirst());
            assertEquals(cursor, window.active().state().getCursor());
            assertEquals(List.of("unchanged"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void disablingDuringCaptureRejectsItsLateDropInFilesAndNotes(boolean notes) throws Exception {
        configure(notes);
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged"))) {
            open(window, notes);
            var sidebar = window.ui.sidebar;
            var order = sidebar.order();
            var source = sidebar.placement.header(SidebarState.Content.SEARCH).view().bounds();
            var target = sidebar.placement.header(SidebarState.Content.FOLDERS).view().bounds();
            window.pointer(PointerEvent.Kind.PRESS, source.y(), source.x() + 5);
            arm(window);
            window.pointer(PointerEvent.Kind.DRAG, target.y(), target.x() + 5);
            assertEquals(target.y(), sidebar.insertionRow);
            sidebar.reorderable(false);
            window.frame();
            assertEquals(-1, sidebar.insertionRow);
            window.pointer(PointerEvent.Kind.RELEASE, target.y(), target.x() + 5);
            assertEquals(order, sidebar.order());
            assertFalse(window.editorView.isMouseSelecting());
            assertEquals(List.of("unchanged"), window.active().tabSession().model().snapshotLines());
        }
    }

    private void arm(EditorWindowFixture window) {
        var state = window.ui.sidebar.placement.header(SidebarState.Content.SEARCH).view().state();
        window.ui.sidebar.tick(state.press().startedAt() + PointerDragPolicy.HOLD_NANOS);
        window.frame();
    }

    private void configure(boolean notes) throws Exception {
        if (notes) VaultConfiguration.create(VaultConfiguration.defaults(directory), StorageOperation.untracked());
    }

    private void open(EditorWindowFixture window, boolean notes) throws Exception {
        window.resize(40, 110);
        window.controller.openFolder(directory);
        window.await(() -> !window.ui.sidebar.tree.loading() && window.ui.sidebar.notesMode() == notes);
        window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
    }

    private void drag(EditorWindowFixture window, boolean enabled) {
        var sidebar = window.ui.sidebar;
        var source = sidebar.placement.header(SidebarState.Content.SEARCH).view().bounds();
        var target = sidebar.placement.header(SidebarState.Content.FOLDERS).view().bounds();
        window.pointer(PointerEvent.Kind.PRESS, source.y(), source.x() + 5);
        arm(window);
        window.pointer(PointerEvent.Kind.DRAG, target.y(), target.x() + 5);
        assertEquals(enabled ? target.y() : -1, sidebar.insertionRow);
        window.pointer(PointerEvent.Kind.RELEASE, target.y(), target.x() + 5);
    }
}
