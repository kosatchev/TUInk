package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Accidental product flags remain readable only as strictly validated, ignored format-2 keys. */
class ReorderSettingsStoreTest {
    @TempDir Path directory;

    @Test void currentSettingsDoNotWriteProductReorderKeysAndLoadingDoesNotRewrite() throws Exception {
        Path file = directory.resolve("settings.properties");
        var defaults = AppSettings.defaults();
        AppSettingsStore.save(file, defaults);
        byte[] original = Files.readAllBytes(file);
        String saved = new String(original, StandardCharsets.ISO_8859_1);
        assertFalse(saved.contains("ui.reorderPalettes=")); assertFalse(saved.contains("ui.reorderTabs="));
        assertEquals(defaults, AppSettingsStore.load(file));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void eitherRetiredValueIsIgnoredWithoutRewritingAndTheNextExplicitWriteOmitsBothKeys() throws Exception {
        Path file = directory.resolve("settings.properties");
        var defaults = AppSettings.defaults();
        AppSettingsStore.save(file, defaults);
        String initial = Files.readString(file, StandardCharsets.ISO_8859_1);
        for (boolean palettes : List.of(false, true)) for (boolean tabs : List.of(false, true)) {
            byte[] original = (initial + "\nui.reorderPalettes=" + palettes + "\nui.reorderTabs=" + tabs + "\n")
                .getBytes(StandardCharsets.ISO_8859_1);
            Files.write(file, original);
            var settings = AppSettingsStore.load(file);
            assertEquals(defaults, settings, "Retired values cannot change runtime preferences");
            assertArrayEquals(original, Files.readAllBytes(file), "A read never rewrites the existing profile");
            AppSettingsStore.save(file, settings);
            String stored = Files.readString(file, StandardCharsets.ISO_8859_1);
            assertTrue(stored.contains("format=2"));
            assertFalse(stored.contains("ui.reorderPalettes=")); assertFalse(stored.contains("ui.reorderTabs="));
            assertEquals(defaults, AppSettingsStore.load(file));
        }
    }

    @Test void malformedRetiredValuesStillUseUnsupportedSettingsAndPreserveTheOriginalBytes() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String initial = Files.readString(file, StandardCharsets.ISO_8859_1);
        for (String key : List.of("ui.reorderPalettes", "ui.reorderTabs")) for (String malformed : List.of("FALSE", "yes", "false ", "")) {
            byte[] original = (initial + "\n" + key + "=" + malformed + "\n").getBytes(StandardCharsets.ISO_8859_1);
            Files.write(file, original);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.loadSnapshot(file));
            assertTrue(failure.getMessage().contains(key), failure.getMessage());
            assertArrayEquals(original, Files.readAllBytes(file));
        }
    }
}
