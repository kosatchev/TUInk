package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesScopeIntegrationTest {
    @TempDir Path directory;

    @Test void scopeTogglesStayOpenAndOutsideDismissDoesNotReachTheDocument() throws Exception {
        var vault = VaultConfiguration.defaults(directory);
        VaultConfiguration.create(vault, StorageOperation.untracked());
        Files.writeString(vault.notesRoot().resolve("a.md"), "---\nfavorited: true\ntags: [Work]\n---\nneedle A");
        Files.writeString(vault.notesRoot().resolve("b.md"), "---\ntags: [Work]\n---\nneedle B");
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged source"))) {
            window.resize(40, 110);
            window.controller.openFolder(directory);
            window.await(() -> window.ui.notesAvailable && window.ui.sidebar.notesMode());
            window.command(TuinkCommand.NOTES_SEARCH);
            var panel = window.ui.sidebar.notesSearch;
            openScope(window);
            toggle(window, 0); // All notes off.
            toggle(window, 1); // Favorite on.
            toggle(window, 4); // Work on.
            assertEquals(Set.of(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""),
                new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work")), panel.selectedScopes());
            assertEquals(dev.tuink.notes.NoteGroups.Scope.all(), window.ui.sidebar.notes.scope(), "Search scopes do not replace the overview selection");
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_LEFT));
            assertFalse(placement(window).popupOpen());
            window.command(TuinkCommand.NOTES_SEARCH);
            window.event(new TextInput("needle"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> panel.completed() && panel.searchStatus().state() == ProjectSearchPresentation.State.COMPLETE);
            assertEquals(2, panel.groups.size()); assertEquals(2, panel.matches());
            assertEquals(2, panel.selectedScopes().size(), "Search and catalog updates retain both checked scopes");
            openScope(window);
            var cursor = window.active().state().getCursor();
            window.pointer(PointerEvent.Kind.PRESS, 8, window.width - 3);
            window.pointer(PointerEvent.Kind.RELEASE, 8, window.width - 3);
            assertFalse(placement(window).popupOpen());
            assertEquals(cursor, window.active().state().getCursor());
            assertFalse(window.editorView.isMouseSelecting());
            assertEquals(List.of("unchanged source"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }

    private static NotesSearchPanel.Placement placement(EditorWindowFixture window) {
        return window.ui.sidebar.placement.notesSearch();
    }

    private static void openScope(EditorWindowFixture window) {
        Rect bounds = placement(window).selector().bounds();
        window.pointer(PointerEvent.Kind.PRESS, bounds.y(), bounds.x() + 3);
        window.pointer(PointerEvent.Kind.RELEASE, bounds.y(), bounds.x() + 3);
        assertTrue(placement(window).popupOpen());
    }

    private static void toggle(EditorWindowFixture window, int index) {
        Rect bounds = placement(window).selector().popupBounds();
        window.pointer(PointerEvent.Kind.PRESS, bounds.y() + index, bounds.x() + 3);
        window.pointer(PointerEvent.Kind.RELEASE, bounds.y() + index, bounds.x() + 3);
        assertTrue(placement(window).popupOpen(), "Choosing one scope keeps the list open for another choice");
    }
}
