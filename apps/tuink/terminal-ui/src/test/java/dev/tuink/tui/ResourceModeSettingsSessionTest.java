package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.style.UiStyles;
import org.junit.jupiter.api.Test;

class ResourceModeSettingsSessionTest {
    @Test void snapshotsAndLaunchOverridesPreserveTheResourcePreference() {
        var ui = UiSessionState.from(AppSettings.defaults());
        assertEquals(ResourceMode.AUTO, ui.resourceModeSetting);
        ui.resourceModeSetting = ResourceMode.MEMORY;
        var saved = ui.settingsSnapshot(UiStyles.Theme.CYAN);
        var session = new AppSettingsSession(saved,
            TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        assertEquals(ResourceMode.MEMORY, session.initialSettings().resourceMode());
        var runtime = UiSessionState.from(session.initialSettings());
        assertEquals(saved, session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME)));
        runtime.resourceModeSetting = ResourceMode.TIME;
        var preferences = session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME));
        assertEquals(ResourceMode.TIME, preferences.resourceMode());
        assertEquals(saved.readingMode(), preferences.readingMode());
        assertEquals(saved.mouseMode(), preferences.mouseMode());
        assertEquals(saved.theme(), preferences.theme());
    }
}
