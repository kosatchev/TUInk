package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogSettingsStoreTest {
    @TempDir Path directory;

    @Test void currentFormatProfilesCanOmitBothOptionsWithoutBeingRewritten() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String previous = Files.readString(path)
            .replaceAll("(?m)^ui\\.logAutoThresholdMiB=.*\\R", "")
            .replaceAll("(?m)^ui\\.logRefreshIntervalMs=.*\\R", "");
        Files.writeString(path, previous);
        var settings = AppSettingsStore.load(path);
        assertEquals(0, settings.logAutoThresholdMiB());
        assertEquals(250, settings.logRefreshIntervalMs());
        assertEquals(previous, Files.readString(path));
    }

    @Test void everySupportedCombinationRoundTripsWithCanonicalFormatTwoValues() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path);
        for (int threshold : new int[] {0, 100, 250, 500, 1000}) {
            for (int interval : new int[] {100, 250, 500, 1000, 2000}) {
                Files.writeString(path, defaults
                    .replace("ui.logAutoThresholdMiB=0", "ui.logAutoThresholdMiB=" + threshold)
                    .replace("ui.logRefreshIntervalMs=250", "ui.logRefreshIntervalMs=" + interval));
                var settings = AppSettingsStore.load(path);
                assertEquals(threshold, settings.logAutoThresholdMiB());
                assertEquals(interval, settings.logRefreshIntervalMs());
                AppSettingsStore.save(path, settings);
                assertEquals(settings, AppSettingsStore.load(path));
                String saved = Files.readString(path);
                assertTrue(saved.lines().anyMatch("format=2"::equals));
                assertTrue(saved.lines().anyMatch(("ui.logAutoThresholdMiB=" + threshold)::equals));
                assertTrue(saved.lines().anyMatch(("ui.logRefreshIntervalMs=" + interval)::equals));
            }
        }
    }

    @Test void omittedOptionsDefaultIndependentlyWithoutDroppingTheOtherPreference() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path);
        Files.writeString(path, defaults.replaceAll("(?m)^ui\\.logAutoThresholdMiB=.*\\R", "")
            .replace("ui.logRefreshIntervalMs=250", "ui.logRefreshIntervalMs=2000"));
        assertEquals(0, AppSettingsStore.load(path).logAutoThresholdMiB());
        assertEquals(2000, AppSettingsStore.load(path).logRefreshIntervalMs());
        Files.writeString(path, defaults.replaceAll("(?m)^ui\\.logRefreshIntervalMs=.*\\R", "")
            .replace("ui.logAutoThresholdMiB=0", "ui.logAutoThresholdMiB=500"));
        assertEquals(500, AppSettingsStore.load(path).logAutoThresholdMiB());
        assertEquals(250, AppSettingsStore.load(path).logRefreshIntervalMs());
    }

    @Test void invalidThresholdsPreserveTheFileAndRepairOnlyThatPreference() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path).replace("ui.logRefreshIntervalMs=250", "ui.logRefreshIntervalMs=1000");
        for (String value : new String[] {"", "-1", "50", "0100", "+100", "100 ", "disabled", "2147483648"}) {
            String invalid = defaults.replace("ui.logAutoThresholdMiB=0", "ui.logAutoThresholdMiB=" + value);
            Files.writeString(path, invalid);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class,
                () -> AppSettingsStore.load(path), value);
            assertEquals(0, failure.repairedSettings().logAutoThresholdMiB());
            assertEquals(1000, failure.repairedSettings().logRefreshIntervalMs());
            assertEquals(invalid, Files.readString(path));
        }
    }

    @Test void invalidRefreshIntervalsPreserveTheFileAndRepairOnlyThatPreference() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String defaults = Files.readString(path).replace("ui.logAutoThresholdMiB=0", "ui.logAutoThresholdMiB=250");
        for (String value : new String[] {"", "0", "-1", "125", "0250", "+250", "250 ", "fast", "2147483648"}) {
            String invalid = defaults.replace("ui.logRefreshIntervalMs=250", "ui.logRefreshIntervalMs=" + value);
            Files.writeString(path, invalid);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class,
                () -> AppSettingsStore.load(path), value);
            assertEquals(250, failure.repairedSettings().logAutoThresholdMiB());
            assertEquals(250, failure.repairedSettings().logRefreshIntervalMs());
            assertEquals(invalid, Files.readString(path));
        }
    }

    @Test void unknownLogPropertiesStillRequireAnExplicitRepairDecision() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String unknown = Files.readString(path) + "ui.logEnabled=true\n";
        Files.writeString(path, unknown);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
        assertEquals(unknown, Files.readString(path));
    }
}
