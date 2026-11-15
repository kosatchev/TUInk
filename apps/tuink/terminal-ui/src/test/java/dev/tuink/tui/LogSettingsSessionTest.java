package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.style.UiStyles;
import org.junit.jupiter.api.Test;

class LogSettingsSessionTest {
    @Test void snapshotsAndLaunchOverridesPreserveBothIndependentLogPreferences() {
        var ui = UiSessionState.from(AppSettings.defaults());
        assertEquals(0, ui.logAutoThresholdMiBSetting);
        assertEquals(250, ui.logRefreshIntervalMsSetting);
        ui.logAutoThresholdMiBSetting = 500;
        ui.logRefreshIntervalMsSetting = 1000;
        ui.resourceModeSetting = ResourceMode.TIME;
        var saved = ui.settingsSnapshot(UiStyles.Theme.CYAN);
        var session = new AppSettingsSession(saved,
            TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        var initial = session.initialSettings();
        assertEquals(500, initial.logAutoThresholdMiB());
        assertEquals(1000, initial.logRefreshIntervalMs());
        assertEquals(ResourceMode.TIME, initial.resourceMode());
        var runtime = UiSessionState.from(initial);
        assertEquals(saved, session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME)));
        runtime.logAutoThresholdMiBSetting = 0;
        runtime.logRefreshIntervalMsSetting = 100;
        var preferences = session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME));
        assertEquals(0, preferences.logAutoThresholdMiB());
        assertEquals(100, preferences.logRefreshIntervalMs());
        assertEquals(ResourceMode.TIME, preferences.resourceMode());
        assertEquals(saved.readingMode(), preferences.readingMode());
        assertEquals(saved.mouseMode(), preferences.mouseMode());
        assertEquals(saved.theme(), preferences.theme());
    }

    @Test void settingsSnapshotsRejectUnsupportedRuntimeChoices() {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.logAutoThresholdMiBSetting = 50;
        assertThrows(IllegalArgumentException.class, () -> ui.settingsSnapshot(UiStyles.Theme.CYAN));
        ui.logAutoThresholdMiBSetting = 0;
        ui.logRefreshIntervalMsSetting = 125;
        assertThrows(IllegalArgumentException.class, () -> ui.settingsSnapshot(UiStyles.Theme.CYAN));
    }
}
