package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuiframe.explorer.Explorer;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExplorerExternalRefreshIntegrationTest {
    @TempDir Path directory;

    @Test
    void onlyOpeningThePickerCreatesItsListing() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            var owner = window.active().uiState();
            assertNull(owner.openFileTree);
            window.controller.openFolder(directory);
            window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading());
            assertNull(owner.openFileTree);
            window.command(TuinkCommand.DOCUMENT_OPEN);
            window.await(() -> !owner.openFileTree.loading());
            assertEquals(directory, owner.openFileTree.root());
            assertTrue(contains(owner.openFileTree, window.document));
        }
    }

    @Test
    void dismissingThePickerClosesItsTreeWithoutStoppingTheSidebar() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openFolder(directory);
            window.await(() -> !window.ui.sidebar.tree.loading());
            window.command(TuinkCommand.DOCUMENT_OPEN);
            var picker = window.tree;
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertNull(window.active().uiState().openFileTree);
            assertThrows(IllegalStateException.class, picker::refresh);
            var created = Files.createFile(directory.resolve("after-dismissal.txt"));
            window.await(() -> contains(window.ui.sidebar.tree, created));
        }
    }

    @Test
    void aBackgroundPickerCatchesUpOnReturnWithoutLosingItsDraftOrSelection() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.command(TuinkCommand.TAB_NEW);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.DOCUMENT_OPEN);
            var picker = window.tree;
            window.await(() -> !picker.loading());
            window.event(KeyStroke.of(KeyStroke.Key.END));
            var selected = picker.state().selectedId();
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("kept-draft"));
            window.command(TuinkCommand.TAB_NEXT);
            assertFalse(picker.autoRefresh());
            var missed = Files.createFile(directory.resolve("while-away.txt"));
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(picker, window.tree);
            assertTrue(picker.autoRefresh());
            window.await(() -> !picker.loading() && contains(picker, missed));
            assertEquals(selected, picker.state().selectedId());
            var focus = window.active().uiState().openFileFocusState;
            assertEquals(OpenFileInputRouter.Focus.LOCATION, focus.focus());
            assertEquals("kept-draft", focus.location().text());
        }
    }

    @Test
    void sidebarUpdatesWithoutRefreshAndKeepsSelectionExpansionAndDraft() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("folder"));
        Path selected = Files.createFile(folder.resolve("selected.txt"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.event(new TextInput("draft "));
            window.controller.openFolder(directory);
            window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading());
            var tree = window.ui.sidebar.tree;
            var folderEntry = tree.snapshot().entries().stream().filter(entry -> entry.path().equals(folder)).findFirst().orElseThrow();
            tree.requestExpansion(folderEntry.id(), true);
            window.await(() -> !tree.loading());
            assertTrue(tree.select(selected));
            window.frame();
            var selectedId = tree.state().selectedId();

            Path created = Files.createFile(folder.resolve("new.txt"));
            window.await(() -> !tree.loading() && contains(tree, created));
            assertSame(tree, window.ui.sidebar.tree);
            assertEquals(selectedId, tree.state().selectedId());
            assertTrue(tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(folder) && entry.expanded()));
            assertEquals(List.of("draft original"), window.active().tabSession().model().snapshotLines());
            assertTrue(window.active().state().isDirty());

            Path renamed = Files.move(created, folder.resolve("renamed.txt"));
            window.await(() -> !tree.loading() && contains(tree, renamed) && !contains(tree, created));
            Files.delete(renamed);
            window.await(() -> !tree.loading() && !contains(tree, renamed));
            assertEquals(selectedId, tree.state().selectedId());
        }
    }

    @Test
    void openFileDialogListsNewFilesWhilePreservingTheLocationDraft() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.command(TuinkCommand.DOCUMENT_OPEN);
            window.await(() -> !window.tree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("unfinished-path"));
            Path created = Files.createFile(directory.resolve("new.txt"));

            window.await(() -> !window.tree.loading() && contains(window.tree, created));
            assertTrue(window.active().uiState().openFileMode);
            assertEquals(OpenFileInputRouter.Focus.LOCATION, window.active().uiState().openFileFocusState.focus());
            assertEquals("unfinished-path", window.active().uiState().openFileFocusState.location().text());
            assertEquals(List.of("original"), window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
        }
    }

    @Test
    void openingAProjectAppliesManualRefreshBeforeTheFirstWindowTurn() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER);
            window.controller.openFolder(directory);
            assertFalse(window.ui.sidebar.tree.autoRefresh());
        }
    }

    @Test
    void preferenceStopsBothTreesPersistsAcrossSessionsAndCatchesUpWhenEnabled() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openFolder(directory);
            window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading());
            assertTrue(window.ui.autoRefreshExplorerSetting);
            window.command(TuinkCommand.SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER);
            assertFalse(window.ui.sidebar.tree.autoRefresh());
            window.command(TuinkCommand.DOCUMENT_OPEN);
            window.await(() -> !window.tree.loading());
            assertFalse(window.tree.autoRefresh());
            Path missed = Files.createFile(directory.resolve("while-disabled.txt"));
            window.frame();
            assertFalse(contains(window.tree, missed));
            assertFalse(contains(window.ui.sidebar.tree, missed));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));

            var settings = window.ui.settingsSnapshot(window.settingsSession.initialSettings().theme());
            var session = new AppSettingsSession(settings, TuiCliOptions.parse(new String[] {"--read"}));
            var ui = UiSessionState.from(session.initialSettings());
            assertFalse(ui.autoRefreshExplorerSetting);
            assertFalse(session.preferences(ui.settingsSnapshot(session.initialSettings().theme())).autoRefreshExplorer());

            window.command(TuinkCommand.SETTINGS_TOGGLE_AUTO_REFRESH_EXPLORER);
            window.await(() -> !window.ui.sidebar.tree.loading() && contains(window.ui.sidebar.tree, missed));
            assertTrue(window.ui.sidebar.tree.autoRefresh());
            assertNull(window.active().uiState().openFileTree);
            window.command(TuinkCommand.DOCUMENT_OPEN);
            assertTrue(window.tree.autoRefresh());
            window.await(() -> !window.tree.loading() && contains(window.tree, missed));
        }
    }

    private static boolean contains(Explorer tree, Path path) {
        return tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(path));
    }
}
