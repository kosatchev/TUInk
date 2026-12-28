package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.explorer.Explorer;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettingsStoreFixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerHiddenSettingsIntegrationTest {
    @Test void explicitKeyboardChangesUseTheSameSavedPreferenceAsTheMenu() throws Exception {
        Path hidden = Files.createFile(directory.resolve(".keyboard.txt"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            open(window, directory);
            window.command(TuinkCommand.EXPLORER_FOCUS);
            window.event(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.PERIOD,
                dev.tuiframe.input.KeyStroke.Modifier.ALT));
            window.await(() -> !window.ui.sidebar.tree.loading() && contains(window.ui.sidebar.tree, hidden));
            assertTrue(window.ui.settingsSnapshot(window.host.theme).showHiddenExplorer());
            window.command(TuinkCommand.FILE_BROWSER_TOGGLE_HIDDEN);
            window.await(() -> !window.ui.sidebar.tree.loading() && !contains(window.ui.sidebar.tree, hidden));
            assertFalse(window.ui.settingsSnapshot(window.host.theme).showHiddenExplorer());
        }
    }
    @Test void anAutomaticRevealCanBeHiddenWithOneExplicitMenuChoice() throws Exception {
        Path hidden = Files.createFile(directory.resolve(".temporarily-revealed.txt"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            open(window, directory);
            var tree = window.ui.sidebar.tree;
            tree.setShowHiddenFiles(true);
            window.await(() -> !tree.loading() && contains(tree, hidden));
            assertFalse(window.ui.showHiddenExplorerSetting, "A temporary reveal does not change the persisted preference");
            window.command(TuinkCommand.MENU_EXPLORER);
            window.selectMenuCommand(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            assertTrue(java.util.stream.IntStream.range(0, window.height).mapToObj(window::screenRow)
                .anyMatch(row -> row.contains("[✓] Show hidden files and folders")));
            window.selectMenuCommand(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.event(dev.tuiframe.input.KeyStroke.of(dev.tuiframe.input.KeyStroke.Key.ENTER));
            window.await(() -> !tree.loading() && !contains(tree, hidden));
            assertFalse(window.ui.showHiddenExplorerSetting);
            assertFalse(tree.showHiddenFiles());
        }
    }
    @TempDir Path directory;

    @Test
    void theExplorerCommandShowsFilesAndFoldersAndRefreshPreservesSelectionExpansionAndDraft() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("folder"));
        Path selected = Files.createFile(folder.resolve("selected.txt"));
        Path hiddenFile = Files.createFile(directory.resolve(".private.txt"));
        Path hiddenFolder = Files.createDirectory(directory.resolve(".secrets"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.event(new TextInput("draft "));
            open(window, directory);
            var tree = window.ui.sidebar.tree;
            assertFalse(window.ui.showHiddenExplorerSetting);
            assertFalse(contains(tree, hiddenFile)); assertFalse(contains(tree, hiddenFolder));
            var entry = tree.snapshot().entries().stream().filter(item -> item.path().equals(folder)).findFirst().orElseThrow();
            tree.requestExpansion(entry.id(), true); window.await(() -> !tree.loading());
            assertTrue(tree.select(selected)); window.frame();
            var searchPreferences = window.ui.searchPreferences;

            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.await(() -> !tree.loading() && contains(tree, hiddenFile) && contains(tree, hiddenFolder));
            assertTrue(window.ui.showHiddenExplorerSetting); assertTrue(tree.showHiddenFiles());
            assertEquals(selected, tree.selectedEntry().path());
            Path later = Files.createFile(directory.resolve(".later.txt"));
            window.command(TuinkCommand.EXPLORER_REFRESH);
            window.await(() -> !tree.loading() && contains(tree, later));
            assertEquals(selected, tree.selectedEntry().path());
            assertTrue(tree.snapshot().entries().stream().anyMatch(item -> item.path().equals(folder) && item.expanded()));
            assertEquals(searchPreferences, window.ui.searchPreferences, "Explorer visibility does not change project-search filters");

            assertTrue(tree.select(hiddenFile)); window.frame();
            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.await(() -> !tree.loading() && !contains(tree, hiddenFile) && !contains(tree, hiddenFolder));
            assertFalse(window.ui.showHiddenExplorerSetting);
            assertNotNull(tree.selectedEntry()); assertNotEquals(hiddenFile, tree.selectedEntry().path());
            assertEquals(List.of("draft original"), window.active().tabSession().model().snapshotLines());
            assertTrue(window.active().state().isDirty());
        }
    }

    @Test
    void visibilitySurvivesRootReplacementDiskReloadAndLaunchOverrides() throws Exception {
        Path firstRoot = Files.createDirectory(directory.resolve("first"));
        Path nextRoot = Files.createDirectory(directory.resolve("next"));
        Path firstHidden = Files.createFile(firstRoot.resolve(".first.txt"));
        Path nextHidden = Files.createFile(nextRoot.resolve(".next.txt"));
        Path preferences = directory.resolve("preferences.properties");
        try (var window = new EditorWindowFixture(firstRoot, false, List.of("original"))) {
            open(window, firstRoot);
            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.await(() -> !window.ui.sidebar.tree.loading() && contains(window.ui.sidebar.tree, firstHidden));
            open(window, nextRoot);
            assertTrue(window.ui.sidebar.tree.showHiddenFiles()); assertTrue(contains(window.ui.sidebar.tree, nextHidden));
            AppSettingsStoreFixtures.save(preferences, window.settingsSession.preferences(
                window.ui.settingsSnapshot(window.settingsSession.initialSettings().theme())));
        }
        var saved = AppSettingsStoreFixtures.loadSnapshot(preferences).settings();
        assertTrue(saved.showHiddenExplorer());
        var session = new AppSettingsSession(saved, TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        assertTrue(session.initialSettings().showHiddenExplorer());
        try (var window = new EditorWindowFixture(nextRoot, List.of("reopened"), session)) {
            open(window, nextRoot);
            assertTrue(window.ui.showHiddenExplorerSetting); assertTrue(contains(window.ui.sidebar.tree, nextHidden));
            assertEquals(saved, session.preferences(window.ui.settingsSnapshot(session.initialSettings().theme())));
        }
    }

    @Test
    void virtualNotesAndFilePickerVisibilityRemainIndependentFromTheExplorerPreference() throws Exception {
        Path hidden = Files.createFile(directory.resolve(".private.txt"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            open(window, directory);
            window.command(TuinkCommand.DOCUMENT_OPEN);
            window.await(() -> !window.tree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.PERIOD, KeyStroke.Modifier.ALT));
            window.await(() -> !window.tree.loading() && contains(window.tree, hidden));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.await(() -> !window.ui.sidebar.tree.loading() && contains(window.ui.sidebar.tree, hidden));
            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            window.await(() -> !window.ui.sidebar.tree.loading() && !contains(window.ui.sidebar.tree, hidden));
            window.command(TuinkCommand.DOCUMENT_OPEN);
            assertTrue(window.tree.showHiddenFiles(), "The file picker retains its own temporary setting");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));

            window.ui.notesAvailable = true; window.ui.sidebar.notesMode(true); window.frame();
            window.ui.sidebar.activate(SidebarState.Content.NOTES); window.frame();
            var scope = window.ui.sidebar.notes.scope();
            window.command(TuinkCommand.EXPLORER_TOGGLE_HIDDEN);
            assertFalse(window.ui.showHiddenExplorerSetting);
            assertFalse(window.ui.sidebar.tree.showHiddenFiles());
            assertTrue(window.ui.sidebar.notesMode()); assertEquals(scope, window.ui.sidebar.notes.scope());
            assertEquals(List.of("original"), window.active().tabSession().model().snapshotLines());
        }
    }

    private static void open(EditorWindowFixture window, Path root) throws Exception {
        window.controller.openFolder(root);
        window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading()
            && window.ui.sidebar.tree.root().equals(root));
    }
    private static boolean contains(Explorer tree, Path path) {
        return tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(path));
    }
}
