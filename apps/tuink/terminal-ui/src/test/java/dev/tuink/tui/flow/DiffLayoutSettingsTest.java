package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiffLayoutSettingsTest {
    @TempDir Path directory;
    @Test void layoutDefaultsToUnifiedAndParallelRoundTripsWithoutChangingOtherSettings() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String base = Files.readString(path).lines().filter(line -> !line.startsWith("ui.diffLayout=")).collect(Collectors.joining("\n"));
        Files.writeString(path, base); assertEquals(DiffLayout.UNIFIED, AppSettingsStore.load(path).diffLayout());
        Files.writeString(path, base + "\nui.diffLayout=parallel\n");
        var parallel = AppSettingsStore.load(path); assertEquals(DiffLayout.PARALLEL, parallel.diffLayout());
        assertEquals(AppSettings.defaults().palettes(), parallel.palettes());
        AppSettingsStore.save(path, parallel); assertEquals(parallel, AppSettingsStore.load(path));
    }
    @Test void invalidLayoutRequiresTheExistingExplicitSettingsRepairFlow() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        Files.writeString(path, Files.readString(path).replace("ui.diffLayout=unified", "ui.diffLayout=unknown"));
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
    }
}
