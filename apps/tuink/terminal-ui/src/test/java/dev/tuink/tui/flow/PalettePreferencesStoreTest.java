package dev.tuink.tui.flow;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PalettePreferencesStoreTest {
    @TempDir Path root;
    private Properties defaults(Path path) throws Exception {
        AppSettingsStore.save(path, AppSettings.defaults());
        Properties values = new Properties();
        try (var input = Files.newInputStream(path)) { values.load(input); }
        return values;
    }
    private void write(Path path, Properties values) throws Exception {
        try (var output = Files.newOutputStream(path)) { values.store(output, "test preferences"); }
    }
    @Test void optionalLayoutUsesDefaultsAndAllFieldsRoundTrip() throws Exception {
        Path path = root.resolve("settings.properties"); var values = defaults(path);
        values.keySet().removeIf(key -> key.toString().startsWith("palettes.")); write(path, values);
        assertEquals(PalettePreferences.defaults(), AppSettingsStore.load(path).palettes());
        values.setProperty("palettes.width", "40"); values.setProperty("palettes.filesHeight", "12");
        values.setProperty("palettes.searchHeight", "24"); values.setProperty("palettes.filesExpanded", "false");
        values.setProperty("palettes.searchExpanded", "true"); values.setProperty("palettes.searchFirst", "true");
        values.setProperty("palettes.order", "file_search,files,notes,note_search,git,git_branches,history");
        values.setProperty("palettes.maximized", "search"); values.setProperty("palettes.visible", "true");
        values.setProperty("palettes.filesHints", "false"); values.setProperty("palettes.searchHints", "false"); write(path, values);
        var settings = AppSettingsStore.load(path);
        assertEquals(new PalettePreferences(40, 12, 24, false, true, true, PalettePreferences.Maximized.SEARCH, true, false, false, PalettePreferences.defaultContextual(), PalettePreferences.defaultOrder(true), PalettePreferences.Layout.CUSTOM, PalettePreferences.Id.FILES), settings.palettes());
        AppSettingsStore.save(path, settings); assertEquals(settings, AppSettingsStore.load(path));
    }
    @Test void contextualLayoutsOrderAndMaximumRoundTripWithCurrentOptionalDefaults() throws Exception {
        Path path = root.resolve("all-palettes.properties"); var values = defaults(path);
        values.setProperty("palettes.order", "history,git_branches,files,notes,file_search,note_search,git");
        values.setProperty("palettes.maximized", "git_branches");
        values.setProperty("palettes.layout", "single"); values.setProperty("palettes.singlePalette", "git_branches");
        values.setProperty("palettes.notesExpanded", "false"); values.setProperty("palettes.noteSearchExpanded", "true");
        values.setProperty("palettes.gitBranchesHeight", "27"); values.setProperty("palettes.gitBranchesHints", "false");
        write(path, values); var settings = AppSettingsStore.load(path);
        assertEquals(PalettePreferences.Id.HISTORY, settings.palettes().order().getFirst());
        assertEquals(PalettePreferences.Maximized.GIT_BRANCHES, settings.palettes().maximized());
        assertEquals(PalettePreferences.Layout.SINGLE, settings.palettes().layout());
        assertEquals(PalettePreferences.Id.GIT_BRANCHES, settings.palettes().singlePalette());
        var branches = settings.palettes().contextual().stream().filter(p -> p.id() == PalettePreferences.Id.GIT_BRANCHES).findFirst().orElseThrow();
        assertEquals(27, branches.height()); assertFalse(branches.hints());
        AppSettingsStore.save(path, settings); assertEquals(settings, AppSettingsStore.load(path));
    }
    @Test void malformedContextualFieldsAndConflictingOrdersPreserveTheProfile() throws Exception {
        for (var entry : java.util.List.of(Map.entry("palettes.notesExpanded", "yes"), Map.entry("palettes.gitBranchesHeight", "0"),
            Map.entry("palettes.historyHints", "FALSE"), Map.entry("palettes.layout", "Equal"),
            Map.entry("palettes.singlePalette", "search"), Map.entry("palettes.order", "files,files"),
            Map.entry("palettes.order", "file_search,files,notes,note_search,git,git_branches,history"))) {
            Path path = root.resolve("invalid.properties"); var values = defaults(path); values.setProperty(entry.getKey(), entry.getValue());
            write(path, values); byte[] before = Files.readAllBytes(path);
            assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path));
            assertArrayEquals(before, Files.readAllBytes(path));
        }
    }
    @Test void malformedAndUnknownLayoutValuesPreserveTheSettingsFile() throws Exception {
        for (var entry : Map.of("palettes.width", "15", "palettes.filesHeight", "0", "palettes.searchHeight", "01",
            "palettes.searchFirst", "yes", "palettes.maximized", "broken", "palettes.unknown", "true",
            "palettes.filesHints", "1", "palettes.searchHints", "TRUE").entrySet()) {
            Path path = root.resolve("settings.properties"); var values = defaults(path);
            values.setProperty(entry.getKey(), entry.getValue()); write(path, values); byte[] before = Files.readAllBytes(path);
            assertThrows(AppSettingsStore.UnsupportedSettingsException.class, () -> AppSettingsStore.load(path), entry.getKey());
            assertArrayEquals(before, Files.readAllBytes(path));
        }
    }
}
