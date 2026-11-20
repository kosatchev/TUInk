package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.flow.AppSettingsStoreFixtures;
import dev.tuink.tui.style.UiStyles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReorderPreferencesTest {
    @TempDir Path directory;

    @Test void retiredFalseValuesDoNotEnterRuntimeOrCliPreferenceSnapshots() throws Exception {
        Path profile = directory.resolve("settings.properties");
        var defaults = AppSettings.defaults();
        AppSettingsStoreFixtures.save(profile, defaults);
        Files.writeString(profile, Files.readString(profile, StandardCharsets.ISO_8859_1)
            + "\nui.reorderPalettes=false\nui.reorderTabs=false\n", StandardCharsets.ISO_8859_1);
        byte[] original = Files.readAllBytes(profile);
        var loaded = AppSettingsStoreFixtures.loadSnapshot(profile).settings();
        assertEquals(defaults, loaded);
        assertArrayEquals(original, Files.readAllBytes(profile));
        var session = new AppSettingsSession(loaded, TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        var runtime = UiSessionState.from(session.initialSettings());
        assertTrue(runtime.readingModeSetting); assertFalse(runtime.mouseModeSetting);
        assertEquals(defaults, session.preferences(runtime.settingsSnapshot(UiStyles.Theme.MONOCHROME)),
            "Retired keys and temporary CLI flags cannot alter saved preferences");
        try (var window = new EditorWindowFixture(directory, java.util.List.of("unchanged document"), session)) {
            assertEquals(defaults, session.preferences(window.ui.settingsSnapshot(window.host.theme)));
            assertEquals(java.util.List.of("unchanged document"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }
}
