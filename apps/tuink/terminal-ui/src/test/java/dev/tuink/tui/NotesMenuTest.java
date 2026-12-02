package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesMenuTest {
    @TempDir Path directory;

    @Test void notesHasAStableSectionAndExistingFunctionKeyCommandsKeepTheirIdentity() {
        var ui = UiSessionState.from(AppSettings.defaults()); var router = new CommandRouter();
        var view = menu(ui, TestSurfaces.source(ui));
        assertEquals(List.of(" File", " Explorer", " Tabs", " Edit", " Git", " Notes", " View", " Settings", " Help"),
            view.menus().stream().map(MenuBar.Menu::label).toList());
        assertEquals(5, TopMenuController.NOTES_INDEX);
        List<TuinkCommand> oldCommands = List.of(MENU_FILE, MENU_EDIT, MENU_VIEW, MENU_TABS, MENU_SETTINGS, MENU_HELP, MENU_EXPLORER);
        List<KeyStroke.Key> oldKeys = List.of(KeyStroke.Key.F1, KeyStroke.Key.F2, KeyStroke.Key.F3, KeyStroke.Key.F4,
            KeyStroke.Key.F5, KeyStroke.Key.F6, KeyStroke.Key.F7);
        for (int index = 0; index < oldKeys.size(); index++)
            assertEquals(oldCommands.get(index).id(), router.invocationFor(KeyStroke.of(oldKeys.get(index))).orElseThrow().id());
        assertTrue(item(view, NOTES_OPEN_FOLDER).enabled());
        assertFalse(item(view, NOTES_USE_CURRENT_FOLDER).enabled());
        for (TuinkCommand command : List.of(NOTES_CREATE, NOTES_PROPERTIES, NOTES_SEARCH, NOTES_REFRESH, NOTES_FOLDER_SETTINGS,
            NOTES_TOGGLE_AUTOMATIC, NOTES_EXIT_MODE))
            assertFalse(item(view, command).enabled(), command.name());
        ui.project.open(directory);
        assertTrue(item(menu(ui, TestSurfaces.source(ui)), NOTES_USE_CURRENT_FOLDER).enabled());
    }

    @Test void semanticNotesMenuOpensFromEveryPresentationWithoutAnEditingEngine() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (var kind : ActiveSurface.Kind.values()) {
            var top = new TopMenuController(); top.openLogOptions();
            var outcome = InputActionDispatcher.dispatchUi(MENU_NOTES, ui, TestSurfaces.source(ui).withKind(kind), top,
                ignored -> fail("Opening a menu cannot change mouse tracking"), () -> fail("Opening a menu cannot change wrapping"));
            assertTrue(outcome.handled());
            assertEquals(MenuBar.State.open(TopMenuController.NOTES_INDEX), top.state());
            assertEquals(TopMenuController.SettingsPage.MAIN, top.settingsPage());
        }
    }

    @Test void activeAndTrashSelectionsExposeOnlyTheirApplicableMutationsAndBusyIoDoesNotBlockOverview() {
        var ui = UiSessionState.from(AppSettings.defaults()); ui.notesAvailable = true;
        ui.project.open(directory); ui.sidebar.notesMode(true); ui.sidebar.activate(SidebarState.Content.NOTES);
        var active = note("active", false); var deleted = note("deleted", true);
        ui.sidebar.notes.update(List.of(active, deleted), true, "");
        select(ui.sidebar.notes, active);
        var current = menu(ui, TestSurfaces.source(ui));
        assertTrue(item(current, NOTES_CREATE).enabled());
        assertTrue(item(current, NOTES_PROPERTIES).enabled()); assertTrue(item(current, NOTES_TRASH).enabled());
        assertFalse(item(current, NOTES_RESTORE).enabled()); assertFalse(item(current, NOTES_DELETE_PERMANENTLY).enabled());

        select(ui.sidebar.notes, deleted);
        current = menu(ui, TestSurfaces.source(ui));
        assertFalse(item(current, NOTES_CREATE).enabled(), "Notes cannot be created in Trash");
        assertFalse(item(current, NOTES_TRASH).enabled());
        assertTrue(item(current, NOTES_RESTORE).enabled()); assertTrue(item(current, NOTES_DELETE_PERMANENTLY).enabled());
        ui.sidebar.mutating = true;
        current = menu(ui, TestSurfaces.source(ui));
        for (TuinkCommand command : List.of(NOTES_OPEN_FOLDER, NOTES_USE_CURRENT_FOLDER, NOTES_PROPERTIES, NOTES_TOGGLE_FAVORITE,
            NOTES_ATTACHMENTS, NOTES_TRASH, NOTES_RESTORE, NOTES_DELETE_PERMANENTLY, NOTES_FOLDER_SETTINGS, NOTES_TOGGLE_AUTOMATIC))
            assertFalse(item(current, command).enabled(), command.name());
        assertTrue(item(current, NOTES_OVERVIEW).enabled()); assertTrue(item(current, NOTES_SEARCH).enabled());
        assertTrue(item(current, NOTES_REFRESH).enabled());
    }

    @Test void aGroupSelectionDisablesRowActionsWhileDocumentOriginCommandsRemainAvailableForOwnerValidation() {
        var ui = UiSessionState.from(AppSettings.defaults()); ui.notesAvailable = true;
        ui.sidebar.notesMode(true); ui.sidebar.focused = true;
        ui.sidebar.notes.selectScope(dev.tuink.notes.NoteGroups.Scope.all());
        assertNull(ui.sidebar.notes.selectedNote());
        var group = menu(ui, TestSurfaces.source(ui));
        assertFalse(item(group, NOTES_PROPERTIES).enabled()); assertFalse(item(group, NOTES_ATTACHMENTS).enabled());
        assertFalse(item(group, NOTES_DELETE_PERMANENTLY).enabled()); assertTrue(item(group, NOTES_CREATE).enabled());
        ui.sidebar.focused = false;
        var document = menu(ui, TestSurfaces.source(ui).withKind(ActiveSurface.Kind.LIVE_PREVIEW));
        assertTrue(item(document, NOTES_PROPERTIES).enabled()); assertTrue(item(document, NOTES_ATTACHMENTS).enabled());
        ui.sidebar.notesMode(false);
        assertFalse(item(menu(ui, TestSurfaces.source(ui)), NOTES_PROPERTIES).enabled());
    }

    @Test void sortingAndDateLabelsFollowOnlyTheNotesPresentationPreferences() {
        var ui = UiSessionState.from(AppSettings.defaults()); ui.notesAvailable = true; ui.sidebar.notesMode(true);
        var original = ui.sidebar.preferences();
        assertTrue(item(menu(ui, TestSurfaces.source(ui)), NOTES_SORT_MODIFIED).indicator().selected());
        ui.sidebar.notes.command(NotesPanel.Command.SORT_TITLE);
        ui.sidebar.notes.command(NotesPanel.Command.TOGGLE_DATES);
        var sorted = menu(ui, TestSurfaces.source(ui));
        assertEquals("Title", item(sorted, NOTES_SORT_TITLE).label());
        assertTrue(item(sorted, NOTES_SORT_TITLE).indicator().selected());
        assertFalse(item(sorted, NOTES_SORT_REVERSE).indicator().selected());
        assertTrue(item(sorted, NOTES_TOGGLE_DATES).indicator().selected());
        assertEquals(original, ui.sidebar.preferences(), "Notes sorting must not change Files dock preferences");
    }

    @Test void automaticOpeningIsAnExplicitCheckedVaultPreferenceAlsoAvailableOutsideNotesMode() {
        var ui = UiSessionState.from(AppSettings.defaults()); ui.project.open(directory); ui.notesAvailable = true;
        ui.notesAutomatic = true;
        var item = item(menu(ui, TestSurfaces.source(ui)), NOTES_TOGGLE_AUTOMATIC);
        assertTrue(item.enabled()); assertTrue(item.indicator().selected());
        assertEquals("Expand Notes automatically", item.label());
        assertFalse(ui.sidebar.notesMode());
        ui.notesAutomatic = false;
        item = item(menu(ui, TestSurfaces.source(ui)), NOTES_TOGGLE_AUTOMATIC);
        assertTrue(item.enabled()); assertFalse(item.indicator().selected());
        ui.notesAvailable = false;
        assertFalse(item(menu(ui, TestSurfaces.source(ui)), NOTES_TOGGLE_AUTOMATIC).enabled());
    }

    private NotesPanel.Note note(String name, boolean deleted) {
        return new NotesPanel.Note(directory.resolve(name + ".md"), name, List.of(), false, deleted, false, Instant.EPOCH, Instant.EPOCH, "");
    }
    private static void select(NotesPanel panel, NotesPanel.Note note) {
        var previous = panel.preferences(); var expanded = new HashSet<>(previous.expanded());
        var group = note.deleted() ? dev.tuink.notes.NoteGroups.Group.TRASH : dev.tuink.notes.NoteGroups.Group.ALL;
        expanded.add("group:" + group);
        panel.restore(new NotesPanel.Preferences(previous.sort(), previous.descending(), previous.dates(), expanded,
            new dev.tuink.notes.NoteGroups.Scope(group, ""), "group:" + group + ":note:" + note.path(), previous.tree()));
        assertEquals(note.path(), panel.selectedNote().path());
    }
    private static TopMenuView menu(UiSessionState ui, ActiveSurface surface) {
        return TopMenuView.build(ui, List.of(), -1, "Cyan", new CommandRouter(), MenuBar.State.open(TopMenuController.NOTES_INDEX), surface);
    }
    private static MenuBar.Item<?> item(TopMenuView view, TuinkCommand command) {
        return MenuTestSupport.item(view, TopMenuController.NOTES_INDEX, command);
    }
}
