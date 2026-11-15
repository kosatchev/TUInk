package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogSettingsMenuTest {
    @Test void viewCheckboxProjectsOnlyTheActiveTabsLogState() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var controller = new TopMenuController();
        controller.adopt(MenuBar.State.open(TopMenuController.VIEW_INDEX));
        var ordinary = TestSurfaces.source(ui).withLogMode(false);
        var log = ordinary.withLogMode(true);
        assertEquals("[ ] Log", item(view(ui, controller, ordinary), TopMenuController.VIEW_INDEX,
            TuinkCommand.VIEW_TOGGLE_LOG).label());
        assertEquals("[x] Log", item(view(ui, controller, log), TopMenuController.VIEW_INDEX,
            TuinkCommand.VIEW_TOGGLE_LOG).label());
        assertEquals("[ ] Log", item(view(ui, controller, ordinary), TopMenuController.VIEW_INDEX,
            TuinkCommand.VIEW_TOGGLE_LOG).label());
        assertEquals(0, ui.logAutoThresholdMiBSetting);
        assertEquals(250, ui.logRefreshIntervalMsSetting);
    }

    @Test void logOptionsReflectBothPreferencesAndKeepTheirSemanticCommands() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var controller = new TopMenuController();
        controller.openLogOptions();
        var defaults = items(view(ui, controller, TestSurfaces.source(ui)), TopMenuController.SETTINGS_INDEX);
        assertEquals(List.of("tuink.settings.log-auto-threshold", "tuink.settings.log-refresh-interval",
            "tuink.menu.settings"), ids(defaults));
        assertEquals(List.of("[>] Auto above: Disabled", "[>] Refresh: 250 ms", "[<] Settings"),
            defaults.stream().map(MenuBar.Item::label).toList());
        ui.logAutoThresholdMiBSetting = 1000;
        ui.logRefreshIntervalMsSetting = 2000;
        var changed = items(view(ui, controller, TestSurfaces.source(ui)), TopMenuController.SETTINGS_INDEX);
        assertEquals("[>] Auto above: 1000 MiB", changed.get(0).label());
        assertEquals("[>] Refresh: 2000 ms", changed.get(1).label());
    }

    @Test void everyThresholdIsSelectableWithOneCheckedChoiceAndBackToLogOptions() {
        var ui = UiSessionState.from(AppSettings.defaults());
        int[] thresholds = {0, 100, 250, 500, 1000};
        for (int index = 0; index < thresholds.length; index++) {
            ui.logAutoThresholdMiBSetting = thresholds[index];
            var controller = new TopMenuController();
            controller.openLogAutoThresholds();
            var entries = items(view(ui, controller, TestSurfaces.source(ui)), TopMenuController.SETTINGS_INDEX);
            assertEquals(List.of("tuink.settings.log-auto-disabled", "tuink.settings.log-auto-100-mib",
                "tuink.settings.log-auto-250-mib", "tuink.settings.log-auto-500-mib",
                "tuink.settings.log-auto-1000-mib", "tuink.settings.log-mode"), ids(entries));
            assertEquals(1, entries.stream().filter(e -> e.label().startsWith("[x]")).count());
            String label = index == 0 ? "Disabled" : thresholds[index] + " MiB";
            assertEquals("[x] " + label, entries.get(index).label());
            assertTrue(entries.stream().allMatch(MenuBar.Item::enabled));
            assertEquals("[<] Log mode", entries.getLast().label());
        }
    }

    @Test void everyRefreshIntervalIsSelectableWithOneCheckedChoiceAndBackToLogOptions() {
        var ui = UiSessionState.from(AppSettings.defaults());
        int[] intervals = {100, 250, 500, 1000, 2000};
        for (int index = 0; index < intervals.length; index++) {
            ui.logRefreshIntervalMsSetting = intervals[index];
            var controller = new TopMenuController();
            controller.openLogRefreshIntervals();
            var entries = items(view(ui, controller, TestSurfaces.source(ui)), TopMenuController.SETTINGS_INDEX);
            assertEquals(List.of("tuink.settings.log-refresh-100-ms", "tuink.settings.log-refresh-250-ms",
                "tuink.settings.log-refresh-500-ms", "tuink.settings.log-refresh-1000-ms",
                "tuink.settings.log-refresh-2000-ms", "tuink.settings.log-mode"), ids(entries));
            assertEquals(1, entries.stream().filter(e -> e.label().startsWith("[x]")).count());
            assertEquals("[x] " + intervals[index] + " ms", entries.get(index).label());
            assertTrue(entries.stream().allMatch(MenuBar.Item::enabled));
            assertEquals("[<] Log mode", entries.getLast().label());
        }
    }

    private static TopMenuView view(UiSessionState ui, TopMenuController controller, ActiveSurface surface) {
        return TopMenuView.buildForController(ui, List.of(), -1, "Cyan", new CommandRouter(), controller, surface);
    }

    private static List<MenuBar.Item<?>> items(TopMenuView view, int menu) {
        List<MenuBar.Item<?>> items = new ArrayList<>();
        for (var entry : view.menus().get(menu).entries()) {
            if (entry instanceof MenuBar.Item<?> item) items.add(item);
        }
        return List.copyOf(items);
    }

    private static List<String> ids(List<MenuBar.Item<?>> entries) {
        return entries.stream().map(item -> ((CommandInvocation)item.value()).id().value()).toList();
    }

    private static MenuBar.Item<?> item(TopMenuView view, int menu, TuinkCommand command) {
        return items(view, menu).stream()
            .filter(item -> ((CommandInvocation)item.value()).id().equals(command.id())).findFirst().orElseThrow();
    }
}
