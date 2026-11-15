package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerRefreshSettingsStoreTest {
    @TempDir Path directory;

    @Test
    void automaticRefreshDefaultsToEnabledAndExplicitlyPersistsDisabled() throws Exception {
        Path path = directory.resolve("settings.properties");
        assertTrue(AppSettings.defaults().autoRefreshExplorer());
        AppSettingsStore.save(path, AppSettings.defaults());
        String saved = Files.readString(path);
        assertTrue(saved.contains("ui.autoRefreshExplorer=true"));
        Files.writeString(path, saved.replace("ui.autoRefreshExplorer=true", "ui.autoRefreshExplorer=false"));
        var settings = AppSettingsStore.load(path);
        assertFalse(settings.autoRefreshExplorer());
        AppSettingsStore.save(path, settings);
        assertEquals(settings, AppSettingsStore.load(path));
    }

    @Test
    void missingKeyDefaultsToEnabledAndInvalidValuesRetainTheProfile() throws Exception {
        Path path = directory.resolve("settings.properties");
        AppSettingsStore.save(path, AppSettings.defaults());
        String omitted = Files.readString(path).replaceAll("(?m)^ui\\.autoRefreshExplorer=.*\\R", "");
        Files.writeString(path, omitted);
        assertTrue(AppSettingsStore.load(path).autoRefreshExplorer());

        String invalid = omitted + "ui.autoRefreshExplorer=maybe\n";
        Files.writeString(path, invalid);
        assertThrows(IOException.class, () -> AppSettingsStore.load(path));
        assertEquals(invalid, Files.readString(path));
    }
}
