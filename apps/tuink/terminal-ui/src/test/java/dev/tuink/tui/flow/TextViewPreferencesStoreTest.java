package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.flow.TextViewPreferences.Feature.*;
import static dev.tuink.tui.flow.TextViewPreferences.View.*;
import java.nio.file.*;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextViewPreferencesStoreTest {
    @TempDir Path directory;

    @Test void legacyPreferencesMigrateOnlyToTheEditorAndDoNotChangeTheOtherDefaults() throws Exception {
        Path path = directory.resolve("settings");
        AppSettingsStore.save(path, AppSettings.defaults());
        Properties p = properties(path);
        p.keySet().removeIf(key -> key.toString().startsWith("ui.text."));
        p.setProperty("ui.highlightActiveLineNumber", "false");
        p.setProperty("ui.autoSelectionHighlight", "false");
        write(path, p);
        var views = AppSettingsStore.load(path).textViews();
        assertEquals(new TextViewPreferences.Options(true, false, false, false, true), views.editor());
        assertEquals(TextViewPreferences.defaults(MARKDOWN), views.markdown());
        assertEquals(TextViewPreferences.defaults(DIFF), views.diff());
    }

    @Test void allRepresentationsRoundTripIndependentlyAndDiffNumbersCanBeTurnedOff() throws Exception {
        Path path = directory.resolve("settings");
        AppSettingsStore.save(path, AppSettings.defaults());
        Properties p = properties(path);
        p.setProperty("ui.text.editor.cursorColumn", "true");
        p.setProperty("ui.text.markdown.bracketPair", "true");
        p.setProperty("ui.text.diff.activeLineNumber", "false");
        p.setProperty("ui.text.diff.lineNumbers", "false");
        write(path, p);
        var settings = AppSettingsStore.load(path);
        assertTrue(settings.textViews().editor().cursorColumn());
        assertTrue(settings.textViews().markdown().bracketPair());
        assertFalse(settings.textViews().diff().lineNumbers());
        assertFalse(settings.textViews().diff().activeLineNumber());
        assertFalse(settings.textViews().diff().bracketPair());
        AppSettingsStore.save(path, settings);
        assertEquals(settings, AppSettingsStore.load(path));
    }

    @Test void conflictingNumberOptionsResetOnlyThatPairToTheRepresentationDefaults() throws Exception {
        Path path = directory.resolve("settings");
        AppSettingsStore.save(path, AppSettings.defaults());
        Properties p = properties(path);
        for (String view : new String[] {"editor", "markdown", "diff"}) {
            p.setProperty("ui.text." + view + ".lineNumbers", "false");
            p.setProperty("ui.text." + view + ".activeLineNumber", "true");
            p.setProperty("ui.text." + view + ".cursorColumn", "true");
        }
        write(path, p);
        var views = AppSettingsStore.load(path).textViews();
        for (var view : TextViewPreferences.View.values()) {
            assertEquals(TextViewPreferences.defaults(view).lineNumbers(), views.forView(view).lineNumbers());
            assertEquals(TextViewPreferences.defaults(view).activeLineNumber(), views.forView(view).activeLineNumber());
            assertTrue(views.forView(view).cursorColumn(), "Unrelated choices must survive repair");
        }
    }

    @Test void invalidBooleansAndUnknownTextKeysUseExistingSettingsValidation() throws Exception {
        Path path = directory.resolve("settings");
        AppSettingsStore.save(path, AppSettings.defaults());
        Properties p = properties(path);
        p.setProperty("ui.text.diff.cursorColumn", "invalid"); write(path, p);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
        p.setProperty("ui.text.diff.cursorColumn", "true");
        p.setProperty("ui.text.diff.unknown", "true"); write(path, p);
        assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
    }

    @Test void dependenciesPermitDisablingBothOptionsWithoutADeadEnd() {
        var options = TextViewPreferences.defaults(DIFF);
        assertFalse(options.available(LINE_NUMBERS));
        options = options.toggle(ACTIVE_LINE_NUMBER).toggle(LINE_NUMBERS);
        assertFalse(options.lineNumbers()); assertFalse(options.activeLineNumber());
        assertFalse(options.available(ACTIVE_LINE_NUMBER));
        options = options.toggle(LINE_NUMBERS).toggle(ACTIVE_LINE_NUMBER);
        assertEquals(TextViewPreferences.defaults(DIFF), options);
    }

    private static Properties properties(Path path) throws Exception {
        var result = new Properties(); try (var input = Files.newInputStream(path)) { result.load(input); } return result;
    }
    private static void write(Path path, Properties p) throws Exception {
        try (var output = Files.newOutputStream(path)) { p.store(output, "test"); }
    }
}
