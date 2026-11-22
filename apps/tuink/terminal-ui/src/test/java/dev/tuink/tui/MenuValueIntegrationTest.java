package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.command.TuinkCommand.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.TabInsertMode;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MenuValueIntegrationTest {
    @TempDir Path directory;

    @Test void aThemeIsChosenThroughRealNestedMenuInputAndReflectedWhenReopened() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged"))) {
            window.command(MENU_VIEW);
            window.selectMenuCommand(VIEW_CYCLE_THEME);
            assertEquals(List.of("interface", "theme"), window.menu.state().parents().stream().map(parent -> parent.key()).toList());
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(UiStyles.Theme.BLUE, window.host.theme);
            assertFalse(window.menu.isOpen());
            window.command(MENU_VIEW);
            var view = TopMenuView.buildForController(window.ui, List.of(), -1, window.host.theme.label(),
                new CommandRouter(window.keymap), window.menu, window.controller.activeSurface());
            var themes = MenuTestSupport.items(MenuTestSupport.children(view, TopMenuController.VIEW_INDEX, "interface", "theme"));
            assertEquals(List.of("Blue"), themes.stream().filter(item -> item.indicator().selected()).map(item -> item.label()).toList());
            assertEquals(List.of("unchanged"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }

    @Test void explicitValuesAreIdempotentAndExistingBindingsStillCycle() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged"))) {
            for (int repeat = 0; repeat < 2; repeat++) {
                choose(window, VIEW_CYCLE_GUTTER_DIFF, "HISTOGRAM");
                choose(window, VIEW_CYCLE_TAB_WIDTH, "2");
                choose(window, SETTINGS_CYCLE_TAB_INSERT_MODE, "ALWAYS_TAB");
                choose(window, EXPLORER_CYCLE_WIDTH, "40");
                assertEquals(GutterDiffMode.HISTOGRAM, window.ui.gutterDiffModeSetting);
                assertEquals(2, window.ui.tabWidthSetting);
                assertEquals(TabInsertMode.ALWAYS_TAB, window.ui.tabInsertModeSetting);
                assertEquals(40, window.ui.sidebar.preferredWidth);
            }
            window.command(VIEW_CYCLE_GUTTER_DIFF);
            window.command(VIEW_CYCLE_TAB_WIDTH);
            window.command(SETTINGS_CYCLE_TAB_INSERT_MODE);
            window.command(EXPLORER_CYCLE_WIDTH);
            assertEquals(GutterDiffMode.MYERS, window.ui.gutterDiffModeSetting);
            assertEquals(4, window.ui.tabWidthSetting);
            assertEquals(TabInsertMode.ALWAYS_SPACES_4, window.ui.tabInsertModeSetting);
            assertEquals(24, window.ui.sidebar.preferredWidth);
        }
    }

    @Test void invalidCustomValuesCannotChangePreferencesOrDocumentText() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("unchanged"))) {
            var before = window.ui.settingsSnapshot(window.host.theme);
            for (var command : List.of(VIEW_CYCLE_THEME, VIEW_CYCLE_GUTTER_DIFF, VIEW_CYCLE_TAB_WIDTH,
                SETTINGS_CYCLE_TAB_INSERT_MODE, EXPLORER_CYCLE_WIDTH)) {
                choose(window, command, "invalid");
                assertEquals(before, window.ui.settingsSnapshot(window.host.theme), command.name());
            }
            choose(window, VIEW_CYCLE_TAB_WIDTH, "0");
            choose(window, EXPLORER_CYCLE_WIDTH, "-1");
            assertEquals(before, window.ui.settingsSnapshot(window.host.theme));
            assertEquals(List.of("unchanged"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }

    private static void choose(EditorWindowFixture window, TuinkCommand command, String value) {
        var binding = KeyStroke.of(KeyStroke.Key.F12);
        window.keymap.rebind(binding, new CommandInvocation(command.id(), Map.of("value", value)));
        window.event(binding);
    }
}
