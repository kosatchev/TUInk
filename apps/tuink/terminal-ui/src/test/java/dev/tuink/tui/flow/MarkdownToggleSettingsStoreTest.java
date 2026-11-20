package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarkdownToggleSettingsStoreTest {
    @TempDir Path directory;

    @Test void omittedToggleKeysKeepTheOldTabPairBehaviorWithoutRewritingTheProfile() throws Exception {
        Path file = directory.resolve("settings.properties");
        var defaults = AppSettings.defaults();
        assertFalse(defaults.markdownReplaceTabOnToggle()); assertFalse(defaults.notesMarkdownReplaceTabOnToggle());
        AppSettingsStore.save(file, defaults);
        String previous = Files.readString(file, StandardCharsets.ISO_8859_1)
            .replace("ui.markdownReplaceTabOnToggle=false", "").replace("notes.markdownReplaceTabOnToggle=false", "");
        Files.writeString(file, previous, StandardCharsets.ISO_8859_1);
        assertEquals(defaults, AppSettingsStore.load(file));
        assertEquals(previous, Files.readString(file, StandardCharsets.ISO_8859_1));
    }

    @Test void aMissingNotesKeyInheritsTheParsedOrdinaryChoiceOnlyUntilItIsWritten() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String previous = Files.readString(file, StandardCharsets.ISO_8859_1)
            .replace("ui.markdownReplaceTabOnToggle=false", "ui.markdownReplaceTabOnToggle=true")
            .replace("notes.markdownReplaceTabOnToggle=false", "");
        Files.writeString(file, previous, StandardCharsets.ISO_8859_1);
        var inherited = AppSettingsStore.load(file);
        assertTrue(inherited.markdownReplaceTabOnToggle()); assertTrue(inherited.notesMarkdownReplaceTabOnToggle());
        AppSettingsStore.save(file, inherited);
        String explicit = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(explicit.contains("notes.markdownReplaceTabOnToggle=true"));
        Files.writeString(file, explicit.replace("ui.markdownReplaceTabOnToggle=true", "ui.markdownReplaceTabOnToggle=false"),
            StandardCharsets.ISO_8859_1);
        var independent = AppSettingsStore.load(file);
        assertFalse(independent.markdownReplaceTabOnToggle()); assertTrue(independent.notesMarkdownReplaceTabOnToggle());
    }

    @Test void explicitOrdinaryAndNotesToggleChoicesRoundTripIndependentlyOfTheFreshFileOpeningPolicy() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String defaults = Files.readString(file, StandardCharsets.ISO_8859_1);
        for (boolean ordinary : List.of(false, true)) for (boolean notes : List.of(false, true)) {
            String text = defaults.replace("ui.markdownReplaceTabOnToggle=false", "ui.markdownReplaceTabOnToggle=" + ordinary)
                .replace("notes.markdownReplaceTabOnToggle=false", "notes.markdownReplaceTabOnToggle=" + notes)
                .replace("ui.markdownOpenBothTabs=false", "ui.markdownOpenBothTabs=true")
                .replace("notes.markdownOpenInPreview=false", "notes.markdownOpenInPreview=true");
            Files.writeString(file, text, StandardCharsets.ISO_8859_1);
            var loaded = AppSettingsStore.load(file);
            assertEquals(ordinary, loaded.markdownReplaceTabOnToggle()); assertEquals(notes, loaded.notesMarkdownReplaceTabOnToggle());
            assertTrue(loaded.markdownOpenBothTabs()); assertFalse(loaded.notesMarkdownOpenBothTabs());
            assertFalse(loaded.markdownOpenInPreview()); assertTrue(loaded.notesMarkdownOpenInPreview());
            AppSettingsStore.save(file, loaded);
            assertEquals(loaded, AppSettingsStore.load(file));
            assertTrue(Files.readString(file, StandardCharsets.ISO_8859_1).contains("format=2"));
        }
    }

    @Test void malformedToggleValuesRejectTheProfileWithoutChangingItsBytes() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String defaults = Files.readString(file, StandardCharsets.ISO_8859_1);
        for (String key : List.of("ui.markdownReplaceTabOnToggle", "notes.markdownReplaceTabOnToggle")) {
            byte[] original = defaults.replace(key + "=false", key + "=yes").getBytes(StandardCharsets.ISO_8859_1);
            Files.write(file, original);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.loadSnapshot(file));
            assertTrue(failure.getMessage().contains(key), failure.getMessage());
            assertArrayEquals(original, Files.readAllBytes(file));
        }
    }
}
