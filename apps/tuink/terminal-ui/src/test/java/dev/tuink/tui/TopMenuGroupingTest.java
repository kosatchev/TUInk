package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.command.TuinkCommand.*;

import dev.tuiframe.text.TerminalText;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopMenuGroupingTest {
    @Test void fileAndEditSeparateExistingCommandsIntoTheirUserTasks() {
        var ui = UiSessionState.from(AppSettings.defaults());
        assertEquals(List.of(
            List.of(TAB_NEW, DOCUMENT_OPEN, DOCUMENT_OPEN_ENCODING),
            List.of(DOCUMENT_SAVE, DOCUMENT_SAVE_AS),
            List.of(DOCUMENT_UPDATE_EXTERNAL, DOCUMENT_RESTORE_DELETED, DOCUMENT_DISMISS_DELETED_NOTICE),
            List.of(DOCUMENT_FORMAT, DOCUMENT_REOPEN_ENCODING),
            List.of(GIT_CLONE,GIT_INIT),List.of(DOCUMENT_RECOVER_DRAFTS), List.of(APP_QUIT)), groups(ui, TopMenuController.FILE_INDEX));
        assertEquals(List.of(
            List.of(EDIT_UNDO, EDIT_REDO),
            List.of(EDIT_CUT, EDIT_COPY, EDIT_PASTE, VIEW_PREVIEW_COPY_SOURCE, VIEW_PREVIEW_COPY_TABLE_TSV),
            List.of(EDIT_SELECT_ALL, EDIT_TOGGLE_LINE_COMMENT, EDIT_AUTOFORMAT, LANGUAGE_SYMBOLS, LANGUAGE_NEXT_SYMBOL,
                LANGUAGE_PREVIOUS_SYMBOL, LANGUAGE_DEFINITION, LANGUAGE_REFERENCE), List.of(SEARCH_OPEN, PROJECT_SEARCH_OPEN)),
            groups(ui, TopMenuController.EDIT_INDEX));
    }

    @Test void viewContainsPresentationGroupsWhileSettingsContainsBehaviorGroups() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var view = menu(ui, TopMenuController.VIEW_INDEX, TestSurfaces.source(ui));
        assertEquals(List.of("Show sidebar", "Palettes", "Palette layout", "Interface", "—", "Line wrapping",
            "Show line numbers", "Highlight current line number", "Highlight cursor column", "Matching bracket",
            "Auto highlight selection", "Text appearance", "—", "Markdown", "Diff layout", "Reading mode", "Log mode"),
            rootLabels(view, TopMenuController.VIEW_INDEX));
        var settings = menu(ui, TopMenuController.SETTINGS_INDEX, TestSurfaces.source(ui));
        assertEquals(List.of("Documents", "Text input", "Mouse", "Markdown", "Git", "Search...", "—", "Resource mode", "Log mode options"),
            rootLabels(settings, TopMenuController.SETTINGS_INDEX));
        assertEquals(List.of(SETTINGS_TOGGLE_CONFIRM_ON_CLOSE, SETTINGS_TOGGLE_AUTO_RELOAD_UNMODIFIED,
            SETTINGS_TOGGLE_LOCAL_HISTORY, SETTINGS_TOGGLE_FILE_HISTORY_NOTIFICATIONS),
            commands(MenuTestSupport.children(settings, TopMenuController.SETTINGS_INDEX, "documents")));
        assertFalse(MenuTestSupport.items(view, TopMenuController.VIEW_INDEX).stream()
            .anyMatch(item -> item.value().id().equals(SETTINGS_TOGGLE_AUTO_PAIRS.id())));
    }

    @Test void everyPopupAllocatesDistinctMnemonicsForItsOwnEnabledEntries() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.gitAvailable = true;
        for (var kind : ActiveSurface.Kind.values()) for (int index = 0; index < 9; index++)
            assertMnemonics(menu(ui, index, TestSurfaces.source(ui).withKind(kind)).menus().get(index).entries());
    }

    @Test void paletteLayoutsAreExclusiveAndAvailableForEveryPresentation() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (var kind : ActiveSurface.Kind.values()) for (var mode : dev.tuink.tui.flow.PalettePreferences.Layout.values()) {
            var command = switch (mode) {
                case SINGLE -> VIEW_PALETTES_SINGLE;
                case EQUAL -> VIEW_PALETTES_EQUAL;
                case CUSTOM -> VIEW_PALETTES_CUSTOM;
            };
            var surface = TestSurfaces.source(ui).withKind(kind);
            assertTrue(InputActionDispatcher.dispatchUi(command, ui, surface, null, ignored -> fail(), () -> fail()).handled());
            var view = menu(ui, TopMenuController.VIEW_INDEX, surface);
            var choices = MenuTestSupport.items(MenuTestSupport.children(view, TopMenuController.VIEW_INDEX, "palette-layout"));
            assertEquals(1, choices.stream().filter(item -> item.indicator().selected()).count());
            for (var item : choices) {
                assertTrue(item.enabled());
                assertEquals(item.value().id().equals(command.id()), item.indicator().selected());
                assertTrue(item.indicator() == MenuBar.Indicator.SELECTED || item.indicator() == MenuBar.Indicator.UNSELECTED);
            }
        }
    }

    @Test void unavailableActionsKeepTheirShortLabelsAndUseTheirEnabledState() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.wrapLinesSetting = false;
        ui.readingModeSetting = true;
        for (var kind : ActiveSurface.Kind.values()) {
            var surface = TestSurfaces.source(ui).withKind(kind).withRuntime(false, false);
            var edit = menu(ui, TopMenuController.EDIT_INDEX, surface);
            for (var command : List.of(EDIT_UNDO, EDIT_CUT, EDIT_PASTE)) assertFalse(item(edit, command).enabled());
            assertEquals("Cut", item(edit, EDIT_CUT).label());
            var view = menu(ui, TopMenuController.VIEW_INDEX, surface);
            assertEquals("Wrap by words", item(view, VIEW_TOGGLE_WORD_WRAP).label());
            assertTrue(item(view, VIEW_TOGGLE_WORD_WRAP).indicator().selected());
            assertFalse(item(view, VIEW_TOGGLE_WORD_WRAP).enabled());
            assertEquals("Syntax highlighting", item(view, VIEW_TOGGLE_SYNTAX).label());
            assertFalse(item(view, VIEW_TOGGLE_SYNTAX).enabled());
            var file = menu(ui, TopMenuController.FILE_INDEX, surface);
            assertEquals("Encoding & line endings...", item(file, DOCUMENT_FORMAT).label());
            assertEquals(kind == ActiveSurface.Kind.SOURCE, item(file, DOCUMENT_FORMAT).enabled());
            assertFalse(item(file, DOCUMENT_RESTORE_DELETED).enabled());
            assertFalse(item(file, DOCUMENT_DISMISS_DELETED_NOTICE).enabled());
        }
    }

    @Test void tabWidthChoicesReflectTheActualValueAndTheOldCycleCommandStillWorks() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (int expected : new int[] {4, 2, 4}) {
            assertEquals(expected, ui.tabWidthSetting);
            var settings = menu(ui, TopMenuController.SETTINGS_INDEX, TestSurfaces.source(ui));
            var choices = MenuTestSupport.items(MenuTestSupport.children(settings, TopMenuController.SETTINGS_INDEX, "text-input", "tab-width"));
            assertEquals(List.of(Integer.toString(expected)), choices.stream().filter(item -> item.indicator().selected()).map(item -> item.label()).toList());
            assertTrue(choices.stream().allMatch(item -> item.value().id().equals(VIEW_CYCLE_TAB_WIDTH.id())));
            assertTrue(InputActionDispatcher.dispatchUi(VIEW_CYCLE_TAB_WIDTH, ui, TestSurfaces.source(ui),
                null, ignored -> fail(), () -> fail()).handled());
        }
    }

    @Test void externalActionsAndFrozenHistoryUseTheProjectedDocumentCapabilities() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var frozen = TestSurfaces.source(ui).withKind(ActiveSurface.Kind.FROZEN_PREVIEW).withExternal(true, true, true, false);
        var file = menu(ui, TopMenuController.FILE_INDEX, frozen);
        assertTrue(item(file, DOCUMENT_UPDATE_EXTERNAL).enabled());
        var edit = menu(ui, TopMenuController.EDIT_INDEX, frozen);
        assertTrue(item(edit, EDIT_UNDO).enabled());
        assertFalse(item(edit, EDIT_REDO).enabled());
        var kept = menu(ui, TopMenuController.FILE_INDEX, frozen.withExternal(true, false, false, true));
        assertTrue(item(kept, DOCUMENT_UPDATE_EXTERNAL).enabled());
    }

    private static void assertMnemonics(List<MenuBar.Entry<CommandInvocation>> entries) {
        var used = new HashSet<String>();
        for (var entry : entries) {
            if (entry.mnemonicGraphemeIndex() >= 0) {
                var grapheme = TerminalText.graphemes(entry.label()).get(entry.mnemonicGraphemeIndex());
                String text = entry.label().substring(grapheme.start(), grapheme.end()).toLowerCase(java.util.Locale.ROOT);
                assertTrue(used.add(text), "Duplicate mnemonic: " + text);
                assertTrue(entry.enabled());
            }
            if (entry instanceof MenuBar.Submenu<CommandInvocation> submenu) assertMnemonics(submenu.entries());
        }
    }
    private static List<String> rootLabels(TopMenuView view, int index) {
        return view.menus().get(index).entries().stream().map(entry -> entry instanceof MenuBar.Separator<?> ? "—" : entry.label()).toList();
    }
    private static List<TuinkCommand> commands(List<MenuBar.Entry<CommandInvocation>> entries) {
        return MenuTestSupport.items(entries).stream().map(item -> TuinkCommand.fromId(item.value().id()).orElseThrow()).toList();
    }
    private static List<List<TuinkCommand>> groups(UiSessionState ui, int menuIndex) {
        var entries = menu(ui, menuIndex, TestSurfaces.source(ui)).menus().get(menuIndex).entries();
        List<List<TuinkCommand>> groups = new ArrayList<>();
        var group = new ArrayList<MenuBar.Entry<CommandInvocation>>();
        for (var entry : entries) {
            if (entry instanceof MenuBar.Separator<?>) { assertFalse(group.isEmpty()); groups.add(commands(group)); group.clear(); }
            else group.add(entry);
        }
        assertFalse(group.isEmpty()); groups.add(commands(group));
        return List.copyOf(groups);
    }
    private static TopMenuView menu(UiSessionState ui, int menuIndex, ActiveSurface surface) {
        return TopMenuView.build(ui, List.of(), -1, "Cyan", new CommandRouter(), MenuBar.State.open(menuIndex), surface);
    }
    private static MenuBar.Item<CommandInvocation> item(TopMenuView view, TuinkCommand command) {
        return view.menus().stream().flatMap(menu -> MenuTestSupport.items(menu.entries()).stream())
            .filter(item -> item.value().id().equals(command.id())).findFirst().orElseThrow();
    }
}
