package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.PointerDragPolicy;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NotesFilesPaletteHoldIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void earlyMotionCannotRearmButANewHeldPressReordersTheSameFilesOrNotesDock(boolean notes) throws Exception {
        if (notes) VaultConfiguration.create(VaultConfiguration.defaults(directory), StorageOperation.untracked());
        try (var window = new EditorWindowFixture(directory, "keep.txt", false, List.of("unchanged"))) {
            byte[] original = Files.readAllBytes(window.document);
            var session = window.active().documentSession();
            var cursor = window.active().state().getCursor();
            window.resize(40, 110);
            window.controller.openFolder(directory);
            window.await(() -> !window.ui.sidebar.tree.loading() && window.ui.sidebar.notesMode() == notes);
            window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
            var sidebar = window.ui.sidebar;
            var order = sidebar.order();
            var source = sidebar.placement.header(SidebarState.Content.SEARCH).view().bounds();
            var target = sidebar.placement.header(SidebarState.Content.FOLDERS).view().bounds();
            assertTrue(sidebar.placement.header(SidebarState.Content.SEARCH).view().reorderable());
            assertTrue(sidebar.placement.header(SidebarState.Content.FOLDERS).view().reorderable());

            window.pointer(PointerEvent.Kind.PRESS, source.y(), source.x() + 5);
            long pressed = sidebar.placement.header(SidebarState.Content.SEARCH).view().state().press().startedAt();
            window.pointer(PointerEvent.Kind.DRAG, source.y(), source.x() + 6);
            window.pointer(PointerEvent.Kind.DRAG, source.y(), source.x() + 5);
            // Drive the existing owner clock port beyond the hold deadline, without sleeping
            // or replacing the widget state. Returning to the origin must remain cancelled.
            sidebar.tick(pressed + PointerDragPolicy.HOLD_NANOS * 2);
            window.frame();
            assertEquals(-1L, sidebar.placement.header(SidebarState.Content.SEARCH).view().state()
                .nanosUntilWakeup(pressed + PointerDragPolicy.HOLD_NANOS * 2));
            window.pointer(PointerEvent.Kind.DRAG, target.y(), target.x() + 5);
            assertEquals(-1, sidebar.insertionRow);
            window.pointer(PointerEvent.Kind.RELEASE, target.y(), target.x() + 5);
            assertEquals(order, sidebar.order());
            assertTrue(sidebar.expanded(SidebarState.Content.FOLDERS));
            assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));

            window.pointer(PointerEvent.Kind.PRESS, source.y(), source.x() + 5);
            pressed = sidebar.placement.header(SidebarState.Content.SEARCH).view().state().press().startedAt();
            sidebar.tick(pressed + PointerDragPolicy.HOLD_NANOS);
            window.frame();
            assertEquals(-1, sidebar.insertionRow, "Stationary holding arms but does not start a drag");
            window.pointer(PointerEvent.Kind.DRAG, target.y(), target.x() + 5);
            assertEquals(target.y(), sidebar.insertionRow);
            window.pointer(PointerEvent.Kind.RELEASE, target.y(), target.x() + 5);
            var moved = new java.util.ArrayList<>(order);
            moved.remove(SidebarState.Content.SEARCH); moved.addFirst(SidebarState.Content.SEARCH);
            assertEquals(moved, sidebar.order());
            assertTrue(sidebar.expanded(SidebarState.Content.FOLDERS));
            assertTrue(sidebar.expanded(SidebarState.Content.SEARCH));
            assertSame(session, window.active().documentSession());
            assertEquals(cursor, window.active().state().getCursor());
            assertEquals(List.of("unchanged"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            assertArrayEquals(original, Files.readAllBytes(window.document));
        }
    }
}
