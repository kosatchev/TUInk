package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.DOCUMENT_SAVE;
import static dev.tuink.tui.command.TuinkCommand.MENU_EDIT;
import static dev.tuink.tui.command.TuinkCommand.MENU_EXPLORER;
import static dev.tuink.tui.command.TuinkCommand.MENU_FILE;
import static dev.tuink.tui.command.TuinkCommand.MENU_HELP;
import static dev.tuink.tui.command.TuinkCommand.MENU_NOTES;
import static dev.tuink.tui.command.TuinkCommand.MENU_SETTINGS;
import static dev.tuink.tui.command.TuinkCommand.MENU_TABS;
import static dev.tuink.tui.command.TuinkCommand.MENU_VIEW;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuiframe.widget.MenuBar;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopMenuControllerTest {
    @Test
    void typedLogPagesKeepSelectionWithinSettingsAndResetOnBackCloseOrAnotherMenu() {
        TopMenuController controller = new TopMenuController();
        controller.openLogOptions();
        assertEquals(TopMenuController.SettingsPage.LOG_OPTIONS, controller.settingsPage());
        controller.openLogAutoThresholds();
        assertEquals(TopMenuController.SettingsPage.LOG_AUTO_THRESHOLDS, controller.settingsPage());
        controller.adopt(new MenuBar.State(TopMenuController.SETTINGS_INDEX, 2, 0));
        assertEquals(TopMenuController.SettingsPage.LOG_AUTO_THRESHOLDS, controller.settingsPage());
        controller.openLogRefreshIntervals();
        assertEquals(TopMenuController.SettingsPage.LOG_REFRESH_INTERVALS, controller.settingsPage());
        assertEquals(MenuBar.State.open(TopMenuController.SETTINGS_INDEX), controller.state());
        controller.openLogOptions();
        assertEquals(TopMenuController.SettingsPage.LOG_OPTIONS, controller.settingsPage());
        controller.openFor(CommandInvocation.of(MENU_SETTINGS.id()));
        assertEquals(TopMenuController.SettingsPage.MAIN, controller.settingsPage());
        controller.openLogOptions();
        controller.adopt(MenuBar.State.open(TopMenuController.VIEW_INDEX));
        assertEquals(TopMenuController.SettingsPage.MAIN, controller.settingsPage());
        controller.openLogAutoThresholds();
        controller.close();
        assertEquals(TopMenuController.SettingsPage.MAIN, controller.settingsPage());
        assertFalse(controller.isOpen());
    }

    @Test
    void resourceSubpageKeepsItsLifetimeOnlyInsideTheSettingsMenu() {
        TopMenuController controller = new TopMenuController();
        controller.openResourceModes();
        assertTrue(controller.resourceModesOpen());
        assertEquals(TopMenuController.SETTINGS_INDEX, controller.state().openMenuIndex());
        controller.adopt(new MenuBar.State(TopMenuController.SETTINGS_INDEX, 2, 0));
        assertTrue(controller.resourceModesOpen());
        controller.openFor(CommandInvocation.of(MENU_SETTINGS.id()));
        assertFalse(controller.resourceModesOpen(), "Back returns to the ordinary Settings page");
        controller.openResourceModes();
        controller.adopt(MenuBar.State.open(TopMenuController.FILE_INDEX));
        assertFalse(controller.resourceModesOpen());
        controller.openResourceModes();
        controller.close();
        assertFalse(controller.resourceModesOpen());
    }

    @Test
    void semanticMenuCommandsOpenAllNineVisualMenuIndices() {
        TopMenuController controller = new TopMenuController();
        List<TuinkCommand> commands = List.of(
            MENU_FILE,
            MENU_EXPLORER,
            MENU_EDIT,
            MENU_VIEW,
            MENU_TABS,
            MENU_SETTINGS,
            MENU_HELP,
            MENU_NOTES,
            TuinkCommand.MENU_GIT
        );

        for (int index = 0; index < commands.size(); index++) {
            assertTrue(controller.openFor(CommandInvocation.of(commands.get(index).id())));
            assertTrue(controller.isOpen());
            assertEquals(index, controller.state().openMenuIndex());
        }
    }

    @Test
    void unrelatedCommandDoesNotMutateStateAndCloseIsExplicit() {
        TopMenuController controller = new TopMenuController();
        controller.adopt(new MenuBar.State(2, 4, 1));

        assertFalse(controller.openFor(CommandInvocation.of(DOCUMENT_SAVE.id())));
        assertEquals(new MenuBar.State(2, 4, 1), controller.state());

        controller.close();
        assertEquals(MenuBar.State.closed(), controller.state());
        assertFalse(controller.isOpen());
    }

    @Test
    void keyboardOpenCommandResetsExistingSelectionInsteadOfTogglingClosed() {
        TopMenuController controller = new TopMenuController();
        controller.adopt(new MenuBar.State(0, 3, 2));

        assertTrue(controller.openFor(CommandInvocation.of(MENU_FILE.id())));

        assertEquals(MenuBar.State.open(0), controller.state());
    }
}
