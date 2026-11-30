package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.GutterDiffFlag;
import dev.tuink.core.GutterDiffMarker;
import dev.tuink.core.GutterDiffMode;
import dev.tuink.core.Position;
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

    @Test void autoStageOnSaveUpdatesOnlyTheSavedFileAndPreservesAManualPartialStage() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("auto-stage repo"));
        Path file = Files.writeString(repo.resolve("tracked.txt"), "base\r\n");
        Path other = Files.writeString(repo.resolve("other.txt"), "other\n");
        Files.writeString(repo.resolve(".gitattributes"), "*.txt text eol=crlf\n");
        git(repo, "init", "-b", "main"); git(repo, "add", "."); git(repo, "commit", "-m", "BASE");
        Files.writeString(other, "unrelated\n");

        var save = KeyStroke.of(KeyStroke.Key.S, KeyStroke.Modifier.CTRL);
        try (var window = new EditorWindowFixture(repo, "tracked.txt", false, List.of("base\r", ""))) {
            window.await(() -> window.ui.gitSettingsRepository != null);
            String repository = window.ui.gitSettingsRepository;
            assertFalse(window.ui.gitPreferences.autoStage(repository));
            window.event(new TextInput("first "));
            window.event(save);
            window.await(() -> !window.active().state().isDirty());
            assertEquals("base", git(repo, "show", ":tracked.txt"));

            window.event(KeyStroke.of(KeyStroke.Key.F5));
            window.selectMenuCommand(TuinkCommand.SETTINGS_TOGGLE_GIT_AUTO_STAGE);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertTrue(window.ui.gitPreferences.autoStage(repository));
            assertEquals(Set.of(repository), window.ui.settingsSnapshot(window.host.theme).git().autoStageRepositories());

            window.event(new TextInput("second "));
            window.event(save);
            window.await(() -> !window.active().state().isDirty()
                && window.ui.sidebar.git.rows().contains("▾ Staged (1)"));
            assertEquals("Saved · Staged", window.active().uiState().notification.message);
            assertEquals("first second base", git(repo, "show", ":tracked.txt"));
            assertEquals("other", git(repo, "show", ":other.txt"));

            window.event(new TextInput("third "));
            window.event(save);
            window.await(() -> !window.active().state().isDirty());
            assertEquals("first second third base", git(repo, "show", ":tracked.txt"));
            assertEquals("first second third base\r\n", Files.readString(file));

            Path partial = Files.writeString(directory.resolve("partial"), "first base\n");
            String object = git(repo, "hash-object", "-w", partial.toString());
            git(repo, "update-index", "--cacheinfo", "100644," + object + ",tracked.txt");
            window.event(new TextInput("fourth "));
            window.event(save);
            window.await(() -> !window.active().state().isDirty());
            assertTrue(Files.readString(file).contains("fourth"));
            assertEquals(object, git(repo, "rev-parse", ":tracked.txt"));
            assertEquals("other", git(repo, "show", ":other.txt"));
        }
    }

    @Test void gitGutterKeepsSavedChangesThroughStageAndReopenAndGivesUnsavedEditsPriority() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("gutter-repo"));
        Path file = Files.writeString(repo.resolve("script.txt"), "start\r\nbefore\r\nkeep-a\r\ndeleted\r\nkeep-b\r\nkeep-c\r\nend\r\n");
        git(repo, "init", "-b", "main"); git(repo, "add", "."); git(repo, "commit", "-m", "BASE");
        var saved = List.of("start", "after", "keep-a", "keep-b", "keep-c", "added", "end", "");
        var grayEdit = new GutterDiffMarker(GutterDiffFlag.MODIFIED, true);
        var grayDelete = new GutterDiffMarker(GutterDiffFlag.DELETED, true);
        var grayAdd = new GutterDiffMarker(GutterDiffFlag.ADDED, true);
        var coloredEdit = new GutterDiffMarker(GutterDiffFlag.MODIFIED, false);
        var coloredAdd = new GutterDiffMarker(GutterDiffFlag.ADDED, false);
        List<String> edited;
        try (var window = new EditorWindowFixture(repo, "script.txt", false, saved)) {
            var engine = window.active().tabSession().engine();
            window.await(() -> grayEdit.equals(engine.gutterDiffMarkerForLine(1)));
            assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(0));
            assertEquals(grayDelete, engine.gutterDiffMarkerForLine(3));
            assertEquals(grayAdd, engine.gutterDiffMarkerForLine(5));
            assertFalse(window.ui.sidebar.visible);
            assertEquals(window.host.styles.windows().renderGutterModifiedHistorical(),
                window.screenStyle(window.rowStartingWith("~2 "), 0));

            window.event(new PasteEvent("scratch\n"));
            window.await(() -> coloredAdd.equals(engine.gutterDiffMarkerForLine(0))
                && grayEdit.equals(engine.gutterDiffMarkerForLine(2)));
            assertEquals(grayDelete, engine.gutterDiffMarkerForLine(4));
            assertEquals(grayAdd, engine.gutterDiffMarkerForLine(6));
            window.active().state().setCursor(new Position(2, 0));
            window.event(new TextInput("draft "));
            window.await(() -> coloredEdit.equals(engine.gutterDiffMarkerForLine(2)));
            assertEquals(window.host.styles.windows().renderGutterModified(),
                window.screenStyle(window.rowStartingWith("~3 "), 0));
            window.command(TuinkCommand.EDIT_UNDO);
            window.await(() -> grayEdit.equals(engine.gutterDiffMarkerForLine(2)));
            window.active().state().setCursor(new Position(2, 0));
            window.event(new TextInput("final "));
            window.event(KeyStroke.of(KeyStroke.Key.S, KeyStroke.Modifier.CTRL));
            window.await(() -> !window.active().state().isDirty()
                && grayEdit.equals(engine.gutterDiffMarkerForLine(2)) && grayAdd.equals(engine.gutterDiffMarkerForLine(0)));
            edited = engine.model().snapshotLines();
            assertEquals(String.join("\n", edited), Files.readString(file));
            git(repo, "add", "script.txt");
        }

        try (var window = new EditorWindowFixture(repo, "script.txt", false, edited)) {
            var engine = window.active().tabSession().engine();
            window.await(() -> grayAdd.equals(engine.gutterDiffMarkerForLine(0))
                && grayEdit.equals(engine.gutterDiffMarkerForLine(2)));
            assertEquals(grayDelete, engine.gutterDiffMarkerForLine(4));
            window.ui.gutterDiffModeSetting = GutterDiffMode.DISABLED;
            window.frame();
            assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(2));
            window.ui.gutterDiffModeSetting = GutterDiffMode.MYERS;
            window.await(() -> grayEdit.equals(engine.gutterDiffMarkerForLine(2)));
            git(repo, "commit", "-m", "UPDATED");
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> GutterDiffMarker.NONE.equals(engine.gutterDiffMarkerForLine(2)));
            assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(0));
        }
    }

    @Test void gitGutterMarksOnlyDistantEditsInAStagedRename() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("renamed"));
        var lines = new ArrayList<>(java.util.stream.IntStream.range(0, 800).mapToObj(i -> "line " + i).toList());
        lines.add("");
        Files.writeString(repo.resolve("old.txt"), String.join("\n", lines));
        git(repo, "init", "-b", "main");
        git(repo, "add", ".");
        git(repo, "commit", "-m", "BASE");
        git(repo, "mv", "old.txt", "new.txt");

        lines.set(1, "first edit");
        lines.set(798, "last edit");
        try (var window = new EditorWindowFixture(repo, "new.txt", false, lines)) {
            var engine = window.active().tabSession().engine();
            var modified = new GutterDiffMarker(GutterDiffFlag.MODIFIED, true);
            window.await(() -> modified.equals(engine.gutterDiffMarkerForLine(1))
                && modified.equals(engine.gutterDiffMarkerForLine(798)));
            for (int line = 0; line < lines.size(); line++) {
                if (line == 1 || line == 798) continue;
                assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(line), "line " + line);
            }
        }
    }

    @Test void gitGutterUsesTheFileRepositoryAndShowsSavedNewFilesInAnUnbornBranch() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("new-repo"));
        Path other = Files.createDirectory(directory.resolve("other-workspace"));
        git(repo, "init", "-b", "main");
        try (var window = new EditorWindowFixture(repo, "new.txt", false, List.of("a", "b"))) {
            window.controller.openFolder(other);
            var engine = window.active().tabSession().engine();
            var grayAdd = new GutterDiffMarker(GutterDiffFlag.ADDED, true);
            window.await(() -> grayAdd.equals(engine.gutterDiffMarkerForLine(0)) && !window.ui.gitAvailable);
            assertEquals(grayAdd, engine.gutterDiffMarkerForLine(1));
            git(repo, "add", "new.txt");
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> grayAdd.equals(engine.gutterDiffMarkerForLine(1)));
        }
    }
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
