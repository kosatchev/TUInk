package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.ResourceMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourceModeSettingsStoreTest {
    @TempDir Path directory;

    @Test void allModesRoundTripAsCanonicalCurrentFormatValues() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path);
        for (ResourceMode mode : ResourceMode.values()) {
            String value = mode.name().toLowerCase(Locale.ROOT);
            Files.writeString(path, defaults.replace("ui.resourceMode=auto", "ui.resourceMode=" + value));
            var settings = AppSettingsStore.load(path);
            assertEquals(mode, settings.resourceMode());
            AppSettingsStore.save(path, settings);
            assertEquals(settings, AppSettingsStore.load(path));
            assertTrue(Files.readString(path).lines().anyMatch(("ui.resourceMode=" + value)::equals));
            assertTrue(Files.readString(path).lines().anyMatch("format=2"::equals));
        }
    }

    @Test void oldCurrentFormatProfilesUseAutoWithoutBeingRewritten() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String previous = Files.readString(path).replaceAll("(?m)^ui\\.resourceMode=.*\\R", "");
        Files.writeString(path, previous);
        assertEquals(ResourceMode.AUTO, AppSettingsStore.load(path).resourceMode());
        assertEquals(previous, Files.readString(path));
    }

    @Test void invalidModesAndUnknownPropertiesStillRequireExplicitRepair() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path);
        for (String value : new String[] {"AUTO", "fast", "memory "}) {
            String invalid = defaults.replace("ui.resourceMode=auto", "ui.resourceMode=" + value);
            Files.writeString(path, invalid);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class,
                () -> AppSettingsStore.load(path));
            assertEquals(ResourceMode.AUTO, failure.repairedSettings().resourceMode());
            assertEquals(invalid, Files.readString(path));
        }
        String unknown = defaults + "ui.resourceBudget=64\n";
        Files.writeString(path, unknown);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
        assertEquals(unknown, Files.readString(path));
    }
}
