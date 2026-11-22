package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.*;
import dev.tuink.project.git.RepositoryDeletedFile;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeletedGitFileIntegrationTest {
    @TempDir Path root;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void missingFilesOpenReadOnlyAndRestoreThroughTheStandardBannerOrFileMenu(boolean mouse) throws Exception {
        Path file = deletedFile(); byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        try (var window = new EditorWindowFixture(root, false, List.of("another document"))) {
            var tab = open(window, file);
            assertEquals(RepositoryDeletedFile.Source.INDEX, tab.saved.source());
            assertEquals("staged\n", tab.copyAll()); assertTrue(tab.tools().isEmpty());
            assertFalse(Files.exists(file)); assertFalse(window.tabs.getFirst().state().isDirty());
            int textRow = row(window, "staged");
            assertTrue(window.screenStyle(textRow, window.screenRow(textRow).indexOf("staged")).inverse(), "The file view starts with the shared inverse caret");
            int row = row(window, "File deleted");
            assertEquals(window.host.styles.windows().notifyWarning(), window.screenStyle(row, window.ui.sidebar.placement.documentBounds().x()));
            if (mouse) {
                int x = window.screenRow(row).lastIndexOf("Restore");
                window.pointer(PointerEvent.Kind.PRESS, row, x + 1);
                window.pointer(PointerEvent.Kind.RELEASE, row, x + 1);
            } else {
                window.command(TuinkCommand.MENU_FILE);
                window.selectMenuCommand(TuinkCommand.DOCUMENT_RESTORE_DELETED);
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            }
            window.await(() -> Files.exists(file) && window.context.activePresentation() instanceof TerminalEditorApp.EditorTab editor
                && file.equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding())));
            assertEquals("staged\n", Files.readString(file)); assertTrue(tab.restored);
            assertNull(tab.banner()); assertTrue(tab.closed()); assertFalse(window.context.presentations().contains(tab)); assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
            window.await(() -> !window.ui.sidebar.tree.snapshot().loading()
                && window.ui.sidebar.tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(file) && !entry.virtual()));
        }
    }

    @Test void rightClickOffersContextualExplorerActionsAndRestoreAlsoWorksFromADeletionDiff() throws Exception {
        Path file = deletedFile();
        try (var window = new EditorWindowFixture(root, false, List.of("another document"))) {
            window.resize(40, 120); window.controller.openFolder(root);
            window.await(() -> window.ui.gitAvailable && window.ui.sidebar.tree != null
                && !window.ui.sidebar.tree.snapshot().loading()
                && window.ui.sidebar.tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(file) && entry.virtual()));
            int row = row(window, "gone.txt"), x = window.screenRow(row).indexOf("gone.txt");
            window.event(new PointerEvent(row, x, PointerEvent.Kind.PRESS, PointerEvent.Button.RIGHT, java.util.Set.of()));
            assertTrue(window.menu.isOpen()); assertEquals(TopMenuController.EXPLORER_INDEX, window.menu.state().openMenuIndex());
            var explorerMenu = TopMenuView.buildForController(window.ui, List.of(), -1, window.host.theme.label(),
                new CommandRouter(window.keymap), window.menu, window.controller.activeSurface());
            assertTrue(MenuTestSupport.item(explorerMenu, TopMenuController.EXPLORER_INDEX, TuinkCommand.FOLDER_OPEN).enabled());
            assertTrue(MenuTestSupport.item(explorerMenu, TopMenuController.EXPLORER_INDEX, TuinkCommand.EXPLORER_REFRESH).enabled());
            assertTrue(MenuTestSupport.item(explorerMenu, TopMenuController.EXPLORER_INDEX, TuinkCommand.EXPLORER_OPEN_DELETED).enabled());
            window.selectMenuCommand(TuinkCommand.EXPLORER_DIFF_DELETED); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.context.activePresentation() instanceof DiffTab);
            assertFalse(Files.exists(file));
            window.command(TuinkCommand.EXPLORER_RESTORE_DELETED);
            window.await(() -> Files.exists(file) && window.context.activePresentation() instanceof TerminalEditorApp.EditorTab editor
                && file.equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(editor.documentSession().document().binding())));
            assertEquals("staged\n", Files.readString(file));
        }
    }

    @Test void aRecreatedFileIsKeptAndFailedRestorationLeavesTheVersionAndWarningAvailable() throws Exception {
        Path file = deletedFile();
        try (var window = new EditorWindowFixture(root, false, List.of("another document"))) {
            var tab = open(window, file);
            Files.writeString(file, "newer text");
            window.command(TuinkCommand.DOCUMENT_RESTORE_DELETED);
            window.await(() -> !tab.restoring);
            assertEquals("newer text", Files.readString(file));
            assertFalse(tab.restored); assertNotNull(tab.banner());
            assertSame(tab, window.context.activePresentation()); assertEquals("staged\n", tab.copyAll());
        }
    }

    private DeletedGitFileTab open(EditorWindowFixture window, Path file) throws Exception {
        window.resize(40, 120); window.controller.openFolder(root);
        window.await(() -> window.ui.gitAvailable && window.ui.sidebar.tree != null
            && !window.ui.sidebar.tree.snapshot().loading()
            && window.ui.sidebar.tree.snapshot().entries().stream().anyMatch(entry -> entry.path().equals(file) && entry.virtual()));
        window.command(TuinkCommand.EXPLORER_FOCUS);
        assertTrue(window.ui.sidebar.tree.select(file)); window.frame();
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.context.activePresentation() instanceof DeletedGitFileTab);
        return (DeletedGitFileTab) window.context.activePresentation();
    }
    private Path deletedFile() throws Exception {
        git("init", "-b", "main"); Path file = root.resolve("gone.txt");
        Files.writeString(file, "committed\n"); git("add", "."); git("commit", "-m", "fixture");
        Files.writeString(file, "staged\n"); git("add", "--", "gone.txt"); Files.delete(file); return file;
    }
    private static int row(EditorWindowFixture window, String text) {
        for (int y = 0; y < window.height; y++) if (window.screenRow(y).contains(text)) return y;
        throw new AssertionError("No visible row: " + text);
    }
    private void git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false"));
        command.addAll(List.of(args)); var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
}
