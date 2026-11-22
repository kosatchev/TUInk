package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitMenuIntegrationTest {
    @TempDir Path directory;

    @Test void aNestedFolderOpensGitPalettesAndClosingItKeepsTheOpenDocumentsRepositoryAvailable() throws Exception {
        git(directory, "init", "-b", "main");
        Path nested = Files.createDirectories(directory.resolve("nested"));
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.resize(40, 120);
            window.controller.openFolder(nested);
            window.await(() -> window.ui.gitAvailable && window.ui.sidebar.gitEnabled());
            assertTrue(window.ui.sidebar.gitEnabled(), () -> "Git available=" + window.ui.gitAvailable + " palettes=" + window.ui.sidebar.order() + " status=" + window.ui.sidebar.git.rows());
            assertTrue(window.ui.sidebar.order().contains(SidebarState.Content.GIT_BRANCHES));
            Files.writeString(nested.resolve("fresh.txt"), "created after background discovery");
            assertFalse(window.ui.sidebar.git.rows().stream().anyMatch(row -> row.contains("fresh.txt")));
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertEquals(TopMenuController.GIT_INDEX, window.menu.state().openMenuIndex());
            window.event(new TextInput("s"));
            assertFalse(window.menu.isOpen());
            assertEquals(SidebarState.Content.GIT, window.ui.sidebar.content);
            window.await(() -> window.ui.sidebar.git.rows().stream().anyMatch(row -> row.contains("fresh.txt")));
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertEquals(TopMenuController.GIT_INDEX, window.menu.state().openMenuIndex());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.FOLDER_CLOSE);
            window.await(() -> window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertTrue(window.menu.isOpen());
            assertEquals(List.of("original"), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void ordinaryFoldersStayDisabledAndExplicitRefreshDetectsCreatedOrRemovedRepositories() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openFolder(directory);
            window.await(() -> window.ui.sidebar.git.rows().contains("No Git repository in this folder"));
            assertFalse(window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertFalse(window.menu.isOpen());
            git(directory, "init", "-b", "main");
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertEquals(TopMenuController.GIT_INDEX, window.menu.state().openMenuIndex());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            Files.move(directory.resolve(".git"), directory.resolve("git-backup"));
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> !window.ui.gitAvailable && !window.ui.gitFileHistoryAvailable
                && window.ui.sidebar.git.rows().contains("No Git repository in this folder"));
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertFalse(window.menu.isOpen(), () -> "Git available=" + window.ui.gitAvailable + " palettes=" + window.ui.sidebar.order() + " status=" + window.ui.sidebar.git.rows());
        }
    }

    @Test void changingTheWorkingFolderNeverReusesThePreviousRepositoryMenuState() throws Exception {
        Path repository = Files.createDirectory(directory.resolve("repository"));
        Path ordinary = Files.createDirectory(directory.resolve("ordinary"));
        git(repository, "init", "-b", "main");
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openFolder(repository);
            window.await(() -> window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertTrue(window.menu.isOpen());
            window.controller.openFolder(ordinary);
            window.frame();
            assertFalse(window.ui.gitAvailable);
            assertFalse(window.menu.isOpen(), "A revoked repository must not leave an invisible input owner");
            window.await(() -> window.ui.sidebar.git.rows().contains("No Git repository in this folder"));
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            assertFalse(window.menu.isOpen());
        }
    }

    private static void git(Path folder, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "core.hooksPath=" + folder.resolve("no-hooks")));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", folder.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), output);
    }
}
