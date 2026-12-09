package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.widget.MenuBar;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogSettingsMenuTest {
    @Test void viewCheckboxProjectsOnlyTheActiveTabsLogState() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var controller = new TopMenuController();
        controller.adopt(MenuBar.State.open(TopMenuController.VIEW_INDEX));
        var ordinary = TestSurfaces.source(ui);
        var log = ordinary.withLogMode(ActiveSurface.LogMode.ACTIVE);
        assertFalse(MenuTestSupport.item(view(ui, controller, ordinary), TopMenuController.VIEW_INDEX, TuinkCommand.VIEW_TOGGLE_LOG).indicator().selected());
        assertTrue(MenuTestSupport.item(view(ui, controller, log), TopMenuController.VIEW_INDEX, TuinkCommand.VIEW_TOGGLE_LOG).indicator().selected());
        assertFalse(MenuTestSupport.item(view(ui, controller, ordinary), TopMenuController.VIEW_INDEX, TuinkCommand.VIEW_TOGGLE_LOG).indicator().selected());
        assertEquals(0, ui.logAutoThresholdMiBSetting);
        assertEquals(250, ui.logRefreshIntervalMsSetting);
    }

    @Test void logOptionsReflectBothPreferencesAsNativeSubmenus() {
        var ui = UiSessionState.from(AppSettings.defaults());
        var controller = new TopMenuController();
        controller.openLogOptions();
        assertEquals(List.of("Auto above: Disabled", "Refresh: 250 ms"), activeLabels(ui, controller));
        ui.logAutoThresholdMiBSetting = 1000;
        ui.logRefreshIntervalMsSetting = 2000;
        assertEquals(List.of("Auto above: 1000 MiB", "Refresh: 2000 ms"), activeLabels(ui, controller));
        controller.back();
        assertEquals(TopMenuController.SettingsPage.MAIN, controller.settingsPage());
        assertTrue(controller.isOpen());
    }

    @Test void everyThresholdIsSelectableWithOneRadioChoiceAndBackToLogOptions() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (int threshold : new int[] {0, 100, 250, 500, 1000}) {
            ui.logAutoThresholdMiBSetting = threshold;
            var controller = new TopMenuController(); controller.openLogAutoThresholds();
            var entries = MenuTestSupport.items(MenuTestSupport.activeEntries(view(ui, controller, TestSurfaces.source(ui)), controller.state()));
            assertEquals(5, entries.size());
            assertEquals(List.of(threshold == 0 ? "Disabled" : threshold + " MiB"),
                entries.stream().filter(item -> item.indicator().selected()).map(item -> item.label()).toList());
            assertTrue(entries.stream().allMatch(MenuBar.Item::enabled));
            controller.back();
            assertEquals(TopMenuController.SettingsPage.LOG_OPTIONS, controller.settingsPage());
        }
    }

    @Test void everyRefreshIntervalIsSelectableWithOneRadioChoiceAndBackToLogOptions() {
        var ui = UiSessionState.from(AppSettings.defaults());
        for (int interval : new int[] {100, 250, 500, 1000, 2000}) {
            ui.logRefreshIntervalMsSetting = interval;
            var controller = new TopMenuController(); controller.openLogRefreshIntervals();
            var entries = MenuTestSupport.items(MenuTestSupport.activeEntries(view(ui, controller, TestSurfaces.source(ui)), controller.state()));
            assertEquals(5, entries.size());
            assertEquals(List.of(interval + " ms"), entries.stream().filter(item -> item.indicator().selected()).map(item -> item.label()).toList());
            assertTrue(entries.stream().allMatch(MenuBar.Item::enabled));
            controller.back();
            assertEquals(TopMenuController.SettingsPage.LOG_OPTIONS, controller.settingsPage());
        }
    }

    private static List<String> activeLabels(UiSessionState ui, TopMenuController controller) {
        var view = view(ui, controller, TestSurfaces.source(ui));
        return MenuTestSupport.activeEntries(view, controller.state()).stream().map(MenuBar.Entry::label).toList();
    }
    private static TopMenuView view(UiSessionState ui, TopMenuController controller, ActiveSurface surface) {
        return TopMenuView.buildForController(ui, List.of(), -1, "Cyan", new CommandRouter(), controller, surface);
    }
}
