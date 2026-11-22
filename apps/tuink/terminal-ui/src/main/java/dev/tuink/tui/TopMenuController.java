package dev.tuink.tui;

import static dev.tuink.tui.command.TuinkCommand.MENU_EDIT;
import static dev.tuink.tui.command.TuinkCommand.MENU_EXPLORER;
import static dev.tuink.tui.command.TuinkCommand.MENU_FILE;
import static dev.tuink.tui.command.TuinkCommand.MENU_HELP;
import static dev.tuink.tui.command.TuinkCommand.MENU_NOTES;
import static dev.tuink.tui.command.TuinkCommand.MENU_SETTINGS;
import static dev.tuink.tui.command.TuinkCommand.MENU_TABS;
import static dev.tuink.tui.command.TuinkCommand.MENU_VIEW;

import dev.tuink.editor.command.CommandId;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuiframe.widget.MenuBar;
import java.util.Objects;

/** Application-owned lifecycle for the reusable top-menu state. */
final class TopMenuController {
    static final int FILE_INDEX = 0;
    static final int EXPLORER_INDEX = 1;
    static final int EDIT_INDEX = 2;
    static final int VIEW_INDEX = 3;
    static final int TABS_INDEX = 4;
    static final int SETTINGS_INDEX = 5;
    static final int HELP_INDEX = 6;
    static final int NOTES_INDEX = 7;
    static final int GIT_INDEX = 8;

    enum SettingsPage { MAIN, RESOURCE_MODES, LOG_OPTIONS, LOG_AUTO_THRESHOLDS, LOG_REFRESH_INTERVALS }

    private dev.tuink.tui.flow.TextViewPreferences.Feature textOptionsPage;
    private MenuBar.State state = MenuBar.State.closed();
    private SettingsPage settingsPage = SettingsPage.MAIN;

    MenuBar.State state() {
        return state;
    }

    boolean isOpen() {
        return state.isOpen();
    }

    void adopt(MenuBar.State nextState) {
        state = Objects.requireNonNull(nextState, "nextState");
        if (!state.isOpen() || state.openMenuIndex() != VIEW_INDEX) textOptionsPage = null;
        if (!state.isOpen() || state.openMenuIndex() != SETTINGS_INDEX) settingsPage = SettingsPage.MAIN;
    }

    void close() {
        textOptionsPage = null;
        state = MenuBar.State.closed();
        settingsPage = SettingsPage.MAIN;
    }

    dev.tuink.tui.flow.TextViewPreferences.Feature textOptionsPage() { return textOptionsPage; }

    void openTextOptions(dev.tuink.tui.flow.TextViewPreferences.Feature feature) {
        textOptionsPage = feature;
        settingsPage = SettingsPage.MAIN;
        state = MenuBar.State.open(VIEW_INDEX);
    }

    void openResourceModes() {
        openSettingsPage(SettingsPage.RESOURCE_MODES);
    }

    boolean resourceModesOpen() {
        return settingsPage == SettingsPage.RESOURCE_MODES && state.isOpen()
            && state.openMenuIndex() == SETTINGS_INDEX;
    }

    SettingsPage settingsPage() {
        return settingsPage;
    }

    void openLogOptions() {
        openSettingsPage(SettingsPage.LOG_OPTIONS);
    }

    void openLogAutoThresholds() {
        openSettingsPage(SettingsPage.LOG_AUTO_THRESHOLDS);
    }

    void openLogRefreshIntervals() {
        openSettingsPage(SettingsPage.LOG_REFRESH_INTERVALS);
    }

    private void openSettingsPage(SettingsPage page) {
        settingsPage = page;
        state = MenuBar.State.open(SETTINGS_INDEX);
    }

    /**
     * Opens the menu addressed by a semantic keymap command. The command is
     * consumed only when it denotes one of the top-level menus.
     */
    boolean openFor(CommandInvocation invocation) {
        if (invocation == null) {
            return false;
        }
        int menuIndex = menuIndex(invocation.id());
        if (menuIndex < 0) {
            return false;
        }
        textOptionsPage = null;
        settingsPage = SettingsPage.MAIN;
        state = MenuBar.State.open(menuIndex);
        return true;
    }

    static int menuIndex(CommandId id) {
        if (dev.tuink.tui.command.TuinkCommand.MENU_GIT.id().equals(id)) return GIT_INDEX;
        if (MENU_FILE.id().equals(id)) {
            return FILE_INDEX;
        }
        if (MENU_EDIT.id().equals(id)) {
            return EDIT_INDEX;
        }
        if (MENU_VIEW.id().equals(id)) {
            return VIEW_INDEX;
        }
        if (MENU_TABS.id().equals(id)) {
            return TABS_INDEX;
        }
        if (MENU_SETTINGS.id().equals(id)) {
            return SETTINGS_INDEX;
        }
        if (MENU_HELP.id().equals(id)) {
            return HELP_INDEX;
        }
        if (MENU_EXPLORER.id().equals(id)) {
            return EXPLORER_INDEX;
        }
        if (MENU_NOTES.id().equals(id)) {
            return NOTES_INDEX;
        }
        return -1;
    }
}
