package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitSelectionIntegrationTest {
    @TempDir Path directory;

    @Test void changesMenuOpensTheCapturedSavedDiffAndKeepsBufferUndoIndexAndHead() throws Exception {
        try (var window = fixture(true)) {
            var source = window.active();
            openChanges(window);
            long revision = source.tabSession().model().revision();
            var text = source.tabSession().model().snapshotLines();
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            String head = git(directory, "rev-parse", "HEAD");
            byte[] disk = Files.readAllBytes(window.document);
            openActions(window);
            assertEquals("File: file.txt", window.ui.gitSelection.target());
            assertTrue(screen(window).contains("File: file.txt"));
            assertTrue(window.ui.gitSelection.repository().contains(directory.toString()));
            window.resize(12, 38);
            assertTrue(window.ui.gitSelection.openEnabled(), "A compact layout must retain the selected file");
            window.resize(42, 120);
            assertTrue(window.ui.gitSelection.openEnabled(), "Restoring the layout must not replace the target");
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> window.selected() instanceof DiffTab);
            var diff = (DiffTab) window.selected();
            assertEquals(RepositoryComparison.Kind.STAGED, diff.snapshot.request().kind());
            assertTrue(diff.snapshot.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("staged")));
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals(text, source.tabSession().model().snapshotLines());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
            assertEquals(head, git(directory, "rev-parse", "HEAD"));
            assertArrayEquals(disk, Files.readAllBytes(window.document));
            window.context.activatePresentation(source.presentationId());
            window.frame();
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("base", ""), source.tabSession().model().snapshotLines());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"disk", "index", "head", "branch"})
    void changedSavedInputsCannotOpenThePreviousMenuTarget(String change) throws Exception {
        try (var window = fixture(change.equals("index"))) {
            var source = window.active();
            openChanges(window);
            openActions(window);
            window.selectMenuCommand(TuinkCommand.GIT_SELECTION_OPEN);
            var text = source.tabSession().model().snapshotLines();
            long revision = source.tabSession().model().revision();
            String status = git(directory, "status", "--porcelain=v1", "--", "file.txt");
            switch (change) {
                case "disk" -> Files.writeString(window.document, "different working version\n");
                case "index" -> {
                    String disk = Files.readString(window.document);
                    Files.writeString(window.document, "different staged version\n");
                    git(directory, "add", "file.txt");
                    Files.writeString(window.document, disk);
                }
                case "head" -> git(directory, "commit", "--allow-empty", "-m", "external empty commit");
                case "branch" -> {
                    git(directory, "branch", "other");
                    git(directory, "symbolic-ref", "HEAD", "refs/heads/other");
                }
                default -> throw new AssertionError(change);
            }
            assertEquals(status, git(directory, "status", "--porcelain=v1", "--", "file.txt"));
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            byte[] disk = Files.readAllBytes(window.document);
            String head = git(directory, "rev-parse", "HEAD");
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> warning(window).contains("selection changed")
                || window.menu.isOpen() && !window.ui.gitSelection.openEnabled()
                    && window.ui.gitSelection.status().contains("changed"));
            assertSame(source, window.selected());
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals(text, source.tabSession().model().snapshotLines());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
            assertArrayEquals(disk, Files.readAllBytes(window.document));
            assertEquals(head, git(directory, "rev-parse", "HEAD"));
        }
    }

    @Test void aChangedWorkingRootRevokesTheOriginalSelection() throws Exception {
        try (var window = fixture(false)) {
            openChanges(window);
            openActions(window);
            var target = window.ui.gitSelection.target();
            Path other = Files.createDirectory(directory.resolve("another"));
            git(other, "init", "-b", "other");
            window.controller.openFolder(other);
            window.frame();
            assertFalse(window.ui.gitSelection.openEnabled());
            assertFalse(window.selected() instanceof DiffTab);
            if (window.ui.gitSelection.available()) assertEquals(target, window.ui.gitSelection.target());
        }
    }

    @Test void aSourceUsesItsOwnSavedFileWithoutFocusingTheStatusPalette() throws Exception {
        try (var window = fixture(false)) {
            openChanges(window);
            window.command(TuinkCommand.UI_ESCAPE);
            assertFalse(window.ui.sidebar.focused);
            openActions(window);
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> window.selected() instanceof DiffTab);
            var diff = (DiffTab) window.selected();
            assertEquals(RepositoryComparison.Kind.UNSTAGED, diff.snapshot.request().kind());
            assertEquals(directory.toUri().toString(), diff.snapshot.location().workTree());
        }
    }

    @Test void aBranchMenuUsesTheSelectedRefForBothExistingComparisonModes() throws Exception {
        try (var window = fixture(false)) {
            git(directory, "branch", "topic");
            git(directory, "checkout", "topic");
            Files.writeString(window.document, "topic content\n");
            git(directory, "add", "file.txt");
            git(directory, "commit", "-m", "topic commit");
            git(directory, "checkout", "main");
            window.controller.openFolder(directory);
            openTopic(window);
            openActions(window);
            assertEquals("Branch: topic", window.ui.gitSelection.target());
            assertTrue(window.ui.gitSelection.mergeBaseEnabled());
            invoke(window, TuinkCommand.GIT_SELECTION_MERGE_BASE);
            window.await(() -> window.ui.sidebar.branches.selectedFile() != null);
            assertEquals(RepositoryBranches.Mode.MERGE_BASE,
                window.ui.sidebar.branches.selectedFile().comparison().request().mode());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            openActions(window);
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> window.ui.sidebar.branches.selectedFile() != null);
            assertEquals(RepositoryBranches.Mode.TIPS, window.ui.sidebar.branches.selectedFile().comparison().request().mode());
            assertEquals("topic", window.ui.sidebar.branches.selectedFile().comparison().request().selected().name());
        }
    }

    @Test void aMovedBranchRefRefusesTheCapturedComparison() throws Exception {
        try (var window = fixture(false)) {
            git(directory, "branch", "topic");
            git(directory, "commit", "--allow-empty", "-m", "main advanced");
            window.controller.openFolder(directory);
            openTopic(window);
            openActions(window);
            window.selectMenuCommand(TuinkCommand.GIT_SELECTION_OPEN);
            git(directory, "update-ref", "refs/heads/topic", git(directory, "rev-parse", "HEAD").strip());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.ui.sidebar.branches.selectionStatus().contains("Selected branch changed"));
            assertNull(window.ui.sidebar.branches.selectedFile());
            assertFalse(window.selected() instanceof GitTextTab);
        }
    }

    @Test void aCommitMenuOpensTheChosenCommitInsteadOfTheCurrentBranchSelection() throws Exception {
        try (var window = fixture(false)) {
            window.controller.openFolder(directory);
            window.resize(42, 120);
            window.command(TuinkCommand.GIT_HISTORY);
            var tree = window.ui.sidebar.branches.tree;
            window.await(() -> tree.rows().stream().anyMatch(row -> row.commit() != null));
            for (int i = 0; i < 30 && tree.selectedRow().commit() == null; i++)
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            var request = tree.selectedRow().commit();
            assertNotNull(request);
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            openActions(window);
            assertEquals("Commit: " + request.commit().objectId().substring(0, 7), window.ui.gitSelection.target());
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> window.selected() instanceof GitHistoryTab);
            assertEquals(request, ((GitHistoryTab) window.selected()).selectedCommit());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
        }
    }

    @Test void workingFolderActionsAndAnExternalFilesHistoryUseDifferentRepositories() throws Exception {
        Path main = Files.createDirectory(directory.resolve("main"));
        Path external = Files.createDirectory(directory.resolve("external"));
        git(external, "init", "-b", "foreign");
        Files.writeString(external.resolve("file.txt"), "foreign base\n");
        commit(external, "foreign base");
        Files.writeString(external.resolve("file.txt"), "foreign current\n");
        commit(external, "foreign change");
        try (var window = new EditorWindowFixture(main, "file.txt", false, List.of("main", ""))) {
            git(main, "init", "-b", "main");
            commit(main, "main base");
            window.event(new TextInput("main draft "));
            var mainSource = window.active();
            Files.writeString(window.document, "main saved change\n");
            window.controller.openFolder(main);
            window.controller.openInitialPath(external.resolve("file.txt"), dev.tuink.editor.storage.DocumentOpenMode.DETECT);
            window.await(() -> window.active() != null && external.resolve("file.txt").equals(
                JvmDocumentStorage.boundPhysicalPath(window.active().documentSession().document().binding())));
            var foreignSource = window.active();
            window.command(TuinkCommand.UI_ESCAPE);
            assertFalse(window.ui.sidebar.focused);
            window.event(new TextInput("foreign draft "));
            assertTrue(foreignSource.state().isDirty());
            window.resize(42, 120);
            window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.git.selection() != null);
            openActions(window);
            assertTrue(window.ui.gitSelection.repository().contains(main.toString()));
            closeMenus(window);
            window.command(TuinkCommand.FILE_HISTORY);
            window.await(() -> window.ui.sidebar.history.loaded() == 2);
            long revision = foreignSource.tabSession().model().revision();
            byte[] firstIndex = Files.readAllBytes(main.resolve(".git/index"));
            byte[] secondIndex = Files.readAllBytes(external.resolve(".git/index"));
            openActions(window);
            assertTrue(window.ui.gitSelection.repository().contains(external.toString()));
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertEquals(external, ((FileHistoryDiffTab) window.selected()).repositoryDirectory);
            assertTrue(((FileHistoryDiffTab) window.selected()).diffFiles().fileDiff(0).rows().stream()
                .anyMatch(row -> row.marker() == '+' && row.text().contains("foreign draft")), screen(window));
            assertEquals(main, window.ui.project.root());
            assertEquals(revision, foreignSource.tabSession().model().revision());
            assertTrue(mainSource.state().isDirty());
            assertTrue(foreignSource.state().isDirty());
            assertEquals("foreign current\n", Files.readString(external.resolve("file.txt")));
            assertEquals("main saved change\n", Files.readString(main.resolve("file.txt")));
            assertArrayEquals(firstIndex, Files.readAllBytes(main.resolve(".git/index")));
            assertArrayEquals(secondIndex, Files.readAllBytes(external.resolve(".git/index")));
        }
    }

    @Test void anOutdatedActiveDiffCannotSilentlySelectANewerFileVersion() throws Exception {
        try (var window = fixture(false)) {
            openChanges(window);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof DiffTab);
            var original = (DiffTab) window.selected();
            Files.writeString(window.document, "newer working version\n");
            openActions(window);
            invoke(window, TuinkCommand.GIT_SELECTION_OPEN);
            window.await(() -> warning(window).contains("selection changed"));
            assertSame(original, window.selected());
            assertTrue(original.snapshot.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("working")));
            assertEquals("newer working version\n", Files.readString(window.document));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stagingFromActionsChangesOnlyTheSavedIndexAndPreservesTheDirtySourceAndUndo(boolean fromDiff) throws Exception {
        try (var window = fixture(true)) {
            var source = window.active(); openChanges(window); selectUnstaged(window);
            if (fromDiff) {
                window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof DiffTab);
            }
            var presentation = window.selected();
            var text = source.tabSession().model().snapshotLines(); long revision = source.tabSession().model().revision();
            byte[] disk = Files.readAllBytes(window.document); String head = git(directory, "rev-parse", "HEAD");
            openActions(window); assertTrue(window.ui.gitSelection.stageEnabled());
            window.resize(12, 38); assertTrue(window.ui.gitSelection.stageEnabled());
            window.resize(42, 120);
            invoke(window, TuinkCommand.GIT_STAGE_SAVED);
            window.await(() -> !window.ui.gitWriteBusy && warning(window).contains("Staged saved version"));
            window.await(() -> window.ui.sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Unstaged")));
            assertSame(presentation, window.selected());
            assertEquals(text, source.tabSession().model().snapshotLines());
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals("working\n", git(directory, "show", ":file.txt"));
            assertArrayEquals(disk, Files.readAllBytes(window.document));
            assertEquals(head, git(directory, "rev-parse", "HEAD"));
            if (fromDiff) window.command(TuinkCommand.TAB_CLOSE);
            window.command(TuinkCommand.UI_ESCAPE); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("base", ""), source.tabSession().model().snapshotLines());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"lock", "changed"})
    void failedStageKeepsTheIndexAndDirtySourceAndReportsTheReason(String reason) throws Exception {
        try (var window = fixture(false)) {
            var source = window.active(); openChanges(window); openActions(window);
            assertTrue(window.ui.gitSelection.stageEnabled());
            var text = source.tabSession().model().snapshotLines(); long revision = source.tabSession().model().revision();
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            if (reason.equals("lock")) Files.writeString(directory.resolve(".git/index.lock"), "foreign lock");
            else Files.writeString(window.document, "external change\n");
            invoke(window, TuinkCommand.GIT_STAGE_SAVED);
            window.await(() -> !window.ui.gitWriteBusy && warning(window).contains(reason.equals("lock") ? "index is locked" : "inputs changed"));
            assertSame(source, window.selected());
            assertEquals(text, source.tabSession().model().snapshotLines()); assertEquals(revision, source.tabSession().model().revision());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
            assertEquals(reason.equals("lock") ? "working\n" : "external change\n", Files.readString(window.document));
            if (reason.equals("lock")) assertEquals("foreign lock", Files.readString(directory.resolve(".git/index.lock")));
        }
    }

    private static void selectUnstaged(EditorWindowFixture window) {
        for (int i = 0; i < 20; i++) {
            var selected = window.ui.sidebar.git.selection();
            if (selected != null && selected.request().kind() == RepositoryComparison.Kind.UNSTAGED) return;
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        }
        fail("An unstaged file must be reachable through group headings");
    }

    private EditorWindowFixture fixture(boolean staged) throws Exception {
        var window = new EditorWindowFixture(directory, "file.txt", false, List.of("base", ""));
        git(directory, "init", "-b", "main");
        git(directory, "config", "core.hooksPath", directory.resolve("no-hooks").toString());
        git(directory, "config", "core.autocrlf", "false");
        commit(directory, "base commit");
        if (staged) {
            Files.writeString(window.document, "staged\n");
            git(directory, "add", "file.txt");
        }
        Files.writeString(window.document, "working\n");
        return window;
    }

    private void openChanges(EditorWindowFixture window) throws Exception {
        window.resize(42, 120);
        window.event(new TextInput("draft "));
        window.controller.openFolder(directory);
        window.command(TuinkCommand.GIT_OPEN);
        window.await(() -> window.ui.sidebar.git.selection() != null
            && window.ui.sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
    }

    private static void openActions(EditorWindowFixture window) throws Exception {
        // A queued catalog refresh can revoke the first menu before the test
        // captures an action. Follow its explicit reopen instruction here;
        // changes injected after this method still have to revoke that action.
        for (int attempt = 0; attempt < 3; attempt++) {
            window.event(KeyStroke.of(KeyStroke.Key.F8));
            window.await(() -> window.ui.gitSelection.available());
            window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
            window.await(() -> window.ui.gitSelection.openEnabled()
                || window.ui.gitSelection.status().equals(GitSelectionActions.STALE));
            if (window.ui.gitSelection.openEnabled()) return;
            closeMenus(window);
        }
        fail("Selection did not settle before capturing Actions");
    }

    private static void invoke(EditorWindowFixture window, TuinkCommand command) {
        window.selectMenuCommand(command);
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }

    private static void closeMenus(EditorWindowFixture window) {
        while (window.menu.isOpen()) window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
    }

    private static void openTopic(EditorWindowFixture window) throws Exception {
        window.resize(42, 120);
        window.command(TuinkCommand.GIT_BRANCHES);
        window.await(() -> window.ui.sidebar.branches.tree.catalog() != null);
        window.command(TuinkCommand.SEARCH_OPEN);
        window.event(new TextInput("topic"));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.ui.sidebar.branches.tree.selectedBranch() != null
            && window.ui.sidebar.branches.tree.selectedBranch().name().equals("topic"));
    }

    private static String warning(EditorWindowFixture window) {
        return window.selected().uiState().notification == null ? "" : window.selected().uiState().notification.message;
    }

    private static String screen(EditorWindowFixture window) {
        var result = new StringBuilder();
        for (int row = 0; row < window.height; row++) result.append(window.screenRow(row)).append('\n');
        return result.toString();
    }

    private static void commit(Path folder, String message) throws Exception {
        git(folder, "add", "file.txt");
        git(folder, "commit", "-m", message);
    }

    private static String git(Path folder, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "user.name=Fixture",
            "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
            "-c", "core.hooksPath=" + folder.resolve("no-hooks")));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", folder.resolve("no-global-config").toString());
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        var process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), output);
        return output;
    }
}
