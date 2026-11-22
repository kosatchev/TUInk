package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitWorkspaceIntegrationTest {
    @TempDir Path directory;
    @Test void standaloneNoteOffersItsOwnToolsWithoutEmptyFilePalettesOrAutomaticDockOpening() throws Exception {
        Path root = Files.createDirectory(directory.resolve("repository"));
        var vault = VaultConfiguration.defaults(root); VaultConfiguration.create(vault, StorageOperation.untracked());
        Files.createDirectories(vault.notesRoot());
        Files.writeString(vault.notesRoot().resolve("note.md"), "# First\n\nbody\n");
        git(root, "init", "-b", "main"); git(root, "add", "."); git(root, "commit", "-m", "BASE");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git(root, "rev-parse", "HEAD");
        try (var window = new EditorWindowFixture(vault.notesRoot(), "note.md", false, List.of("# First", "", "body", ""))) {
            window.resize(54, 140); var source = window.active(); long revision = source.tabSession().model().revision();
            window.await(() -> window.ui.gitAvailable && window.ui.notesAvailable && window.ui.sidebar.order().size() == 5 && window.ui.fileHistoryAvailable);
            assertNull(window.ui.project.root()); assertFalse(window.ui.sidebar.focused); assertSame(source, window.selected());
            assertEquals(Set.of(SidebarState.Content.GIT, SidebarState.Content.GIT_BRANCHES, SidebarState.Content.HISTORY,
                SidebarState.Content.NOTES, SidebarState.Content.NOTE_SEARCH), Set.copyOf(window.ui.sidebar.order()));
            assertFalse(window.ui.sidebar.visible); assertNull(window.ui.sidebar.placement);
            assertFalse(window.ui.sidebar.expanded(SidebarState.Content.NOTE_SEARCH));
            assertFalse(window.ui.sidebar.expanded(SidebarState.Content.GIT_BRANCHES));
            assertNull(window.ui.sidebar.tree);
            window.command(TuinkCommand.GIT_OPEN); window.frame();
            assertNull(window.ui.sidebar.placement.header(SidebarState.Content.FOLDERS));
            assertNull(window.ui.sidebar.placement.header(SidebarState.Content.SEARCH));
            window.command(TuinkCommand.GIT_BRANCHES); assertNull(window.ui.sidebar.maximized);
            assertNotNull(window.ui.sidebar.placement.header(SidebarState.Content.GIT));
            assertNotNull(window.ui.sidebar.placement.header(SidebarState.Content.GIT_BRANCHES));
            assertNotNull(window.ui.sidebar.placement.header(SidebarState.Content.NOTES));
            assertNotNull(window.ui.sidebar.placement.header(SidebarState.Content.NOTE_SEARCH));
            assertEquals(revision, source.tabSession().model().revision());
            assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git(root, "rev-parse", "HEAD"));
            assertEquals("# First\n\nbody\n", Files.readString(window.document));
        }
    }
    @Test void switchingToAnOrdinaryDocumentRevokesBothCapabilitiesAndReturningRestoresThem() throws Exception {
        Path root = Files.createDirectory(directory.resolve("repository")), plain = Files.createDirectory(directory.resolve("ordinary"));
        var vault = VaultConfiguration.defaults(root); VaultConfiguration.create(vault, StorageOperation.untracked());
        Files.createDirectories(vault.notesRoot()); Files.writeString(vault.notesRoot().resolve("note.md"), "# First\n");
        Files.writeString(plain.resolve("plain.txt"), "plain\n");
        git(root, "init", "-b", "main"); git(root, "add", "."); git(root, "commit", "-m", "BASE");
        try (var window = new EditorWindowFixture(vault.notesRoot(), "note.md", false, List.of("# First", ""))) {
            window.resize(44, 120); var source = window.active();
            window.await(() -> window.ui.gitAvailable && window.ui.notesAvailable);
            window.event(new TextInput("draft ")); var draft = source.tabSession().model().snapshotLines();
            window.command(TuinkCommand.GIT_OPEN); window.command(TuinkCommand.TAB_NEW);
            window.controller.openInitialPath(plain.resolve("plain.txt"), DocumentOpenMode.DETECT);
            window.await(() -> activePath(window) != null && activePath(window).equals(plain.resolve("plain.txt"))
                && !window.ui.gitAvailable && !window.ui.notesAvailable && window.ui.sidebar.order().isEmpty());
            assertTrue(window.ui.sidebar.order().isEmpty()); assertNull(window.ui.sidebar.placement);
            assertNull(window.ui.sidebar.tree);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.await(() -> window.selected() == source && window.ui.gitAvailable && window.ui.notesAvailable);
            assertEquals(draft, source.tabSession().model().snapshotLines()); assertTrue(source.state().isDirty());
            window.command(TuinkCommand.EDIT_UNDO); assertEquals(List.of("# First", ""), source.tabSession().model().snapshotLines());
        }
    }
    @Test void repositoryRootCommandUsesTheOnlyFilesTreeAndNormalSourceAdmission() throws Exception {
        Path root = Files.createDirectory(directory.resolve("repository"));
        Files.writeString(root.resolve("a.txt"), "first\n"); Files.writeString(root.resolve("b.txt"), "second\n");
        git(root, "init", "-b", "main"); git(root, "add", "."); git(root, "commit", "-m", "BASE");
        try (var window = new EditorWindowFixture(root, "a.txt", false, List.of("first", ""))) {
            window.resize(42, 120); var source = window.active();
            window.await(() -> window.ui.gitAvailable);
            window.command(TuinkCommand.GIT_OPEN);
            assertNull(window.ui.project.root()); assertNull(window.ui.sidebar.tree);
            assertFalse(java.util.stream.IntStream.range(0, window.height).anyMatch(y -> window.screenRow(y).contains("[Working tree]")));
            window.command(TuinkCommand.GIT_OPEN_ROOT);
            window.await(() -> root.equals(window.ui.project.root()) && window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading());
            assertEquals(root, window.ui.sidebar.tree.root());
            window.ui.sidebar.maximized = SidebarState.Content.FOLDERS; window.frame();
            if (java.util.stream.IntStream.range(0, window.height).noneMatch(y -> window.screenRow(y).contains("b.txt")))
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT));
            window.await(() -> java.util.stream.IntStream.range(0, window.height).anyMatch(y -> window.screenRow(y).contains("b.txt")));
            int row = java.util.stream.IntStream.range(0, window.height).filter(y -> window.screenRow(y).contains("b.txt")).findFirst().orElseThrow();
            window.pointer(PointerEvent.Kind.PRESS, row, 7); window.pointer(PointerEvent.Kind.RELEASE, row, 7);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> root.resolve("b.txt").equals(activePath(window)));
            assertFalse(window.ui.sidebar.focused); assertEquals(List.of("first", ""), source.tabSession().model().snapshotLines());
        }
    }
    @Test void aWorkspaceRepositoryKeepsItsPalettesWhenTheActiveFileIsOutsideIt() throws Exception {
        Path repo = repository("workspace"), plain = Files.createDirectory(directory.resolve("plain"));
        Path outside = Files.writeString(plain.resolve("outside.txt"), "outside\n");
        try (var window = new EditorWindowFixture(repo, "tracked.txt", false, List.of("tracked", ""))) {
            var original = window.active(); window.controller.openFolder(repo);
            window.await(() -> window.ui.gitAvailable && window.ui.fileHistoryAvailable);
            window.command(TuinkCommand.TAB_NEW); window.controller.openInitialPath(outside, DocumentOpenMode.DETECT);
            window.await(() -> outside.equals(activePath(window)) && window.ui.gitAvailable && !window.ui.fileHistoryAvailable);
            assertEquals(repo, window.ui.project.root()); assertEquals(repo, window.ui.sidebar.tree.root());
            assertTrue(window.ui.sidebar.available(SidebarState.Content.FOLDERS));
            assertTrue(window.ui.sidebar.available(SidebarState.Content.GIT_BRANCHES));
            assertFalse(window.ui.sidebar.historyEnabled());
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.await(() -> window.selected() == original && window.ui.fileHistoryAvailable);
            assertEquals(List.of("tracked", ""), original.tabSession().model().snapshotLines());
        }
    }
    @Test void fileHistoryUsesTheActiveFilesRepositoryBesideANonGitWorkspace() throws Exception {
        Path repo = repository("file-repository"), plain = Files.createDirectory(directory.resolve("workspace"));
        try (var window = new EditorWindowFixture(repo, "tracked.txt", false, List.of("tracked", ""))) {
            window.controller.openFolder(plain);
            window.await(() -> !window.ui.gitAvailable && window.ui.fileHistoryAvailable);
            assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH, SidebarState.Content.HISTORY), window.ui.sidebar.order());
            window.command(TuinkCommand.FILE_HISTORY);
            window.await(() -> window.ui.sidebar.history.loaded() == 1);
            assertEquals(repo.toUri().toString(), window.ui.sidebar.history.target().context().location().workTree());
            assertEquals(plain, window.ui.sidebar.tree.root()); assertEquals(repo.resolve("tracked.txt"), activePath(window));
            window.command(TuinkCommand.GIT_OPEN_ROOT);
            window.await(() -> repo.equals(window.ui.project.root()) && window.ui.sidebar.tree != null && repo.equals(window.ui.sidebar.tree.root()));
            assertEquals(repo.resolve("tracked.txt"), activePath(window));
        }
    }
    @Test void hidingTheDockSurvivesFileContextChangesAndClosingTheWorkspace() throws Exception {
        Path repo = repository("repository"), plain = Files.createDirectory(directory.resolve("ordinary"));
        Path outside = Files.writeString(plain.resolve("plain.txt"), "plain\n");
        try (var window = new EditorWindowFixture(repo, "tracked.txt", false, List.of("tracked", ""))) {
            window.await(() -> window.ui.gitAvailable && window.ui.fileHistoryAvailable);
            window.command(TuinkCommand.GIT_OPEN); assertTrue(window.ui.sidebar.visible);
            window.command(TuinkCommand.EXPLORER_TOGGLE); assertFalse(window.ui.sidebar.visible);
            window.controller.openInitialPath(outside, DocumentOpenMode.DETECT);
            window.await(() -> outside.equals(activePath(window)) && !window.ui.gitAvailable && !window.ui.fileHistoryAvailable);
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.await(() -> window.ui.gitAvailable && window.ui.fileHistoryAvailable);
            assertFalse(window.ui.sidebar.visible); assertFalse(window.ui.sidebar.focused);
            window.controller.openFolder(repo); window.await(() -> window.ui.gitAvailable);
            assertTrue(window.ui.sidebar.visible);
            window.command(TuinkCommand.FOLDER_CLOSE);
            window.await(() -> window.ui.project.root() == null && window.ui.gitAvailable);
            assertFalse(window.ui.sidebar.visible); assertFalse(window.ui.sidebar.available(SidebarState.Content.FOLDERS));
        }
    }
    private Path repository(String name) throws Exception {
        Path root = Files.createDirectory(directory.resolve(name)); Files.writeString(root.resolve("tracked.txt"), "tracked\n");
        git(root, "init", "-b", "main"); git(root, "add", "."); git(root, "commit", "-m", "BASE"); return root;
    }
    private static Path activePath(EditorWindowFixture window) {
        return window.active() == null ? null : dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(window.active().documentSession().document().binding());
    }
    private static String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + root.resolve("no-hooks"))); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        process.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        process.environment().put("GIT_CONFIG_NOSYSTEM", "1"); process.environment().put("GIT_CONFIG_GLOBAL", root.resolve("no-config").toString());
        var child = process.start(); child.getOutputStream().close(); String text = new String(child.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(child.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, child.exitValue(), text); return text.strip();
    }
}
