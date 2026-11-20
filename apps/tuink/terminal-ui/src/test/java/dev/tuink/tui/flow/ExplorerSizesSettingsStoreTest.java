package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerSizesSettingsStoreTest {
    @TempDir Path directory;

    @Test void missingSizePreferenceRetainsTheExistingProfileAndDefaultsToDisabled() throws Exception {
        Path file = directory.resolve("settings.properties");
        assertFalse(AppSettings.defaults().showExplorerSizes());
        AppSettingsStore.save(file, AppSettings.defaults());
        String old = Files.readString(file, StandardCharsets.ISO_8859_1).replace("ui.showExplorerSizes=false", "");
        Files.writeString(file, old, StandardCharsets.ISO_8859_1);
        assertEquals(AppSettings.defaults(), AppSettingsStore.load(file));
        assertEquals(old, Files.readString(file, StandardCharsets.ISO_8859_1));
    }

    @Test void anExplicitEnabledValueRoundTripsWithoutChangingTheCurrentFormat() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        Files.writeString(file, Files.readString(file, StandardCharsets.ISO_8859_1)
            .replace("ui.showExplorerSizes=false", "ui.showExplorerSizes=true"), StandardCharsets.ISO_8859_1);
        var enabled = AppSettingsStore.load(file); assertTrue(enabled.showExplorerSizes());
        AppSettingsStore.save(file, enabled);
        assertEquals(enabled, AppSettingsStore.load(file));
        assertTrue(Files.readString(file, StandardCharsets.ISO_8859_1).contains("format=2"));
    }

    @Test void aMalformedSizePreferenceRejectsTheProfileAndPreservesItsBytes() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        byte[] bytes = Files.readString(file, StandardCharsets.ISO_8859_1)
            .replace("ui.showExplorerSizes=false", "ui.showExplorerSizes=yes").getBytes(StandardCharsets.ISO_8859_1);
        Files.write(file, bytes);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.loadSnapshot(file));
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }
}
