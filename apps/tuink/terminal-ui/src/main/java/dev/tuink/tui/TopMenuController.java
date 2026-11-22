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
    static final int EDIT_INDEX = 1;
    static final int VIEW_INDEX = 2;
    static final int TABS_INDEX = 3;
    static final int EXPLORER_INDEX = 4;
    static final int GIT_INDEX = 5;
    static final int NOTES_INDEX = 6;
    static final int SETTINGS_INDEX = 7;
    static final int HELP_INDEX = 8;

    static final String RESOURCE_MODES = "resources";
    static final String LOG_OPTIONS = "log-options";
    static final String LOG_AUTO_THRESHOLDS = "log-thresholds";
    static final String LOG_REFRESH_INTERVALS = "log-refresh";

    enum SettingsPage { MAIN, RESOURCE_MODES, LOG_OPTIONS, LOG_AUTO_THRESHOLDS, LOG_REFRESH_INTERVALS }

    private MenuBar.State state = MenuBar.State.closed();

    MenuBar.State state() { return state; }
    boolean isOpen() { return state.isOpen(); }
    void adopt(MenuBar.State nextState) { state = Objects.requireNonNull(nextState, "nextState"); }
    void close() { state = MenuBar.State.closed(); }
    void back() { state = state.back(); }

    static String textOptionsKey(dev.tuink.tui.flow.TextViewPreferences.Feature feature) {
        return "text." + feature.name();
    }

    dev.tuink.tui.flow.TextViewPreferences.Feature textOptionsPage() {
        if (state.openMenuIndex() != VIEW_INDEX || state.parents().isEmpty()) return null;
        String key = state.parents().getLast().key();
        for (var feature : dev.tuink.tui.flow.TextViewPreferences.Feature.values())
            if (textOptionsKey(feature).equals(key)) return feature;
        return null;
    }

    void openTextOptions(dev.tuink.tui.flow.TextViewPreferences.Feature feature) {
        state = MenuBar.State.openPath(VIEW_INDEX, textOptionsKey(feature));
    }

    void openResourceModes() { state = MenuBar.State.openPath(SETTINGS_INDEX, RESOURCE_MODES); }
    boolean resourceModesOpen() { return settingsPage() == SettingsPage.RESOURCE_MODES; }
    void openLogOptions() { state = MenuBar.State.openPath(SETTINGS_INDEX, LOG_OPTIONS); }
    void openLogAutoThresholds() { state = MenuBar.State.openPath(SETTINGS_INDEX, LOG_OPTIONS, LOG_AUTO_THRESHOLDS); }
    void openLogRefreshIntervals() { state = MenuBar.State.openPath(SETTINGS_INDEX, LOG_OPTIONS, LOG_REFRESH_INTERVALS); }

    SettingsPage settingsPage() {
        if (state.openMenuIndex() != SETTINGS_INDEX || state.parents().isEmpty()) return SettingsPage.MAIN;
        return switch (state.parents().getLast().key()) {
            case RESOURCE_MODES -> SettingsPage.RESOURCE_MODES;
            case LOG_OPTIONS -> SettingsPage.LOG_OPTIONS;
            case LOG_AUTO_THRESHOLDS -> SettingsPage.LOG_AUTO_THRESHOLDS;
            case LOG_REFRESH_INTERVALS -> SettingsPage.LOG_REFRESH_INTERVALS;
            default -> SettingsPage.MAIN;
        };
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
