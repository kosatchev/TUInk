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

class ExplorerCompactSizesIntegrationTest {
    @TempDir Path directory;

    @Test void theRealMenuShowsCompactFileSizesWithBlankDirectoriesAndRetainsSelectionExpansionAndDirtyText() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("folder"));
        Path selected = Files.writeString(folder.resolve("selected.txt"), "child");
        Path payload = Files.write(directory.resolve("payload.bin"), new byte[1536]);
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.event(new TextInput("draft ")); open(window, directory);
            var tree = window.ui.sidebar.tree;
            assertFalse(window.ui.showExplorerSizesSetting); assertFalse(tree.showCompactSizes());
            tree.requestExpansion(entry(tree, folder).id(), true);
            window.await(() -> !tree.loading() && tree.snapshot().entries().stream().anyMatch(value -> value.path().equals(selected)));
            assertTrue(tree.select(selected)); window.frame();
            var cursor = window.active().state().getCursor();
            window.command(TuinkCommand.MENU_EXPLORER);
            window.selectMenuCommand(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !tree.loading() && entry(tree, payload).sizeValue().equals("1.5K"));
            assertTrue(tree.showCompactSizes()); assertTrue(window.ui.showExplorerSizesSetting);
            assertEquals("", entry(tree, folder).sizeValue()); assertTrue(entry(tree, folder).expanded());
            assertEquals(selected, tree.selectedEntry().path());
            assertTrue(java.util.stream.IntStream.range(0, window.height).mapToObj(window::screenRow)
                .anyMatch(row -> row.substring(0, Math.min(30, row.length())).contains("payload.bin")
                    && row.substring(0, Math.min(30, row.length())).contains("1.5K")), "The actual sidebar must paint the compact column");
            var idle = tree.snapshot();
            window.frame(); window.frame(); window.frame();
            assertSame(idle, tree.snapshot(), "Idle frames must not request metadata reloads");
            window.command(TuinkCommand.DOCUMENT_OPEN);
            assertFalse(window.tree.showCompactSizes(), "The separate file picker retains its own legacy column policy");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES);
            window.await(() -> !tree.loading() && tree.snapshot().entries().stream().allMatch(value -> value.sizeValue().isEmpty()));
            assertFalse(tree.showCompactSizes()); assertEquals(selected, tree.selectedEntry().path());
            assertTrue(entry(tree, folder).expanded());
            assertEquals(cursor, window.active().state().getCursor());
            assertEquals(List.of("draft original"), window.active().tabSession().model().snapshotLines());
            assertTrue(window.active().state().isDirty()); assertEquals("original", Files.readString(window.document));
        }
    }

    @Test void thePreferenceSurvivesRootReplacementDiskReloadAndTemporaryCliOverrides() throws Exception {
        Path first = Files.createDirectory(directory.resolve("first"));
        Path next = Files.createDirectory(directory.resolve("next"));
        Path file = Files.write(next.resolve("next.bin"), new byte[2048]);
        Path profile = directory.resolve("sizes.properties");
        try (var window = new EditorWindowFixture(first, false, List.of("original"))) {
            open(window, first); window.command(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES);
            open(window, next);
            window.await(() -> entry(window.ui.sidebar.tree, file).sizeValue().equals("2.0K"));
            assertTrue(window.ui.sidebar.tree.showCompactSizes());
            AppSettingsStoreFixtures.save(profile, window.settingsSession.preferences(window.ui.settingsSnapshot(window.host.theme)));
        }
        var saved = AppSettingsStoreFixtures.loadSnapshot(profile).settings(); assertTrue(saved.showExplorerSizes());
        var settings = new AppSettingsSession(saved, TuiCliOptions.parse(new String[] {"--read", "--no-mouse", "--theme=monochrome"}));
        assertTrue(settings.initialSettings().showExplorerSizes());
        try (var window = new EditorWindowFixture(next, List.of("reopened"), settings)) {
            open(window, next);
            window.await(() -> entry(window.ui.sidebar.tree, file).sizeValue().equals("2.0K"));
            assertTrue(window.ui.showExplorerSizesSetting); assertTrue(window.ui.sidebar.tree.showCompactSizes());
            assertEquals(saved, settings.preferences(window.ui.settingsSnapshot(settings.initialSettings().theme())));
            window.ui.notesAvailable = true; window.ui.sidebar.notesMode(true);
            window.ui.sidebar.activate(SidebarState.Content.NOTES); window.frame();
            window.command(TuinkCommand.EXPLORER_TOGGLE_COMPACT_SIZES);
            assertTrue(window.ui.showExplorerSizesSetting, "The Files-only command must not alter virtual Notes presentation");
            assertTrue(window.ui.sidebar.tree.showCompactSizes());
        }
    }

    private static void open(EditorWindowFixture window, Path root) throws Exception {
        window.controller.openFolder(root);
        window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading() && window.ui.sidebar.tree.root().equals(root));
    }
    private static dev.tuiframe.explorer.file.FileTreeModel.Entry entry(Explorer tree, Path path) {
        return tree.snapshot().entries().stream().filter(value -> value.path().equals(path)).findFirst().orElseThrow();
    }
}
