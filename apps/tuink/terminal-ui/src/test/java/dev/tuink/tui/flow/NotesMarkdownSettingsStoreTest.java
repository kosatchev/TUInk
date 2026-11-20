package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesMarkdownSettingsStoreTest {
    @TempDir Path directory;

    @Test void omittedNotesKeysInheritParsedOrdinaryChoicesAndBecomeIndependentAfterSaving() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String defaults = Files.readString(file, StandardCharsets.ISO_8859_1);
        assertTrue(defaults.contains("notes.markdownOpenBothTabs=false"));
        assertTrue(defaults.contains("notes.markdownOpenInPreview=false"));
        for (boolean both : List.of(false, true)) for (boolean preview : List.of(false, true)) {
            String existing = defaults.replace("notes.markdownOpenBothTabs=false", "")
                .replace("notes.markdownOpenInPreview=false", "")
                .replace("ui.markdownOpenBothTabs=false", "ui.markdownOpenBothTabs=" + both)
                .replace("ui.markdownOpenInPreview=false", "ui.markdownOpenInPreview=" + preview);
            Files.writeString(file, existing, StandardCharsets.ISO_8859_1);
            var inherited = AppSettingsStore.load(file);
            assertEquals(both, inherited.notesMarkdownOpenBothTabs());
            assertEquals(preview, inherited.notesMarkdownOpenInPreview());
            assertEquals(existing, Files.readString(file, StandardCharsets.ISO_8859_1), "Loading additive defaults must not rewrite the old profile");

            AppSettingsStore.save(file, inherited);
            String explicit = Files.readString(file, StandardCharsets.ISO_8859_1);
            assertTrue(explicit.contains("format=2"));
            assertTrue(explicit.contains("notes.markdownOpenBothTabs=" + both));
            assertTrue(explicit.contains("notes.markdownOpenInPreview=" + preview));
            Files.writeString(file, explicit.replace("ui.markdownOpenBothTabs=" + both, "ui.markdownOpenBothTabs=" + !both)
                .replace("ui.markdownOpenInPreview=" + preview, "ui.markdownOpenInPreview=" + !preview), StandardCharsets.ISO_8859_1);
            var independent = AppSettingsStore.load(file);
            assertEquals(!both, independent.markdownOpenBothTabs());
            assertEquals(!preview, independent.markdownOpenInPreview());
            assertEquals(both, independent.notesMarkdownOpenBothTabs());
            assertEquals(preview, independent.notesMarkdownOpenInPreview());
        }
    }

    @Test void anExplicitFalseNotesChoiceDoesNotInheritTrueWhileTheOtherMissingKeyStillDoes() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String text = Files.readString(file, StandardCharsets.ISO_8859_1)
            .replace("ui.markdownOpenBothTabs=false", "ui.markdownOpenBothTabs=true")
            .replace("ui.markdownOpenInPreview=false", "ui.markdownOpenInPreview=true")
            .replace("notes.markdownOpenInPreview=false", "");
        Files.writeString(file, text, StandardCharsets.ISO_8859_1);
        var loaded = AppSettingsStore.load(file);
        assertTrue(loaded.markdownOpenBothTabs()); assertTrue(loaded.markdownOpenInPreview());
        assertFalse(loaded.notesMarkdownOpenBothTabs()); assertTrue(loaded.notesMarkdownOpenInPreview());
    }

    @Test void malformedNotesKeysUseTheExistingUnsupportedProfileFlowWithoutChangingItsBytes() throws Exception {
        Path file = directory.resolve("settings.properties");
        AppSettingsStore.save(file, AppSettings.defaults());
        String defaults = Files.readString(file, StandardCharsets.ISO_8859_1);
        for (String key : List.of("notes.markdownOpenBothTabs", "notes.markdownOpenInPreview")) {
            byte[] original = defaults.replace(key + "=false", key + "=yes").getBytes(StandardCharsets.ISO_8859_1);
            Files.write(file, original);
            var failure = assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.loadSnapshot(file));
            assertTrue(failure.getMessage().contains(key), failure.getMessage());
            assertArrayEquals(original, Files.readAllBytes(file));
        }
    }
}
