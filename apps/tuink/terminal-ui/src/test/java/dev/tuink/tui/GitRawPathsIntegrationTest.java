package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.tui.command.TuinkCommand;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class GitRawPathsIntegrationTest {
    @TempDir Path directory;

    private static Path rawPath(Path root) {
        Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        return Path.of(URI.create(root.toUri().toASCIIString() + "data/raw-%FF.md"));
    }

    private Path addRawFile(GitNetworkIntegrationTest support) throws Exception {
        Files.createDirectory(directory.resolve("data"));
        Path file = rawPath(directory);
        Files.writeString(file, "# Before\n");
        Files.writeString(directory.resolve("data/raw-\ufffd.md"), "# Different file\n");
        support.git(directory, "add", "data"); support.git(directory, "commit", "-m", "RAW NAME");
        support.git(directory, "push", "origin", "main");
        return file;
    }

    private TerminalEditorApp.EditorTab open(EditorWindowFixture window, Path file) throws Exception {
        window.command(TuinkCommand.TAB_NEW);
        window.controller.openInitialPath(file, DocumentOpenMode.DETECT);
        window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab tab
            && tab.tabSession().model().getLine(0).equals("# Before"));
        window.await(() -> window.ui.gitAvailable && window.ui.gitFileHistoryAvailable);
        window.ui.autoReloadUnmodifiedFilesSetting = false;
        return window.active();
    }

    private String updateRemote(GitNetworkIntegrationTest support) throws Exception {
        Path other = directory.resolve("remote-copy");
        support.git(directory, "clone", support.bare().toString(), other.toString());
        Files.writeString(rawPath(other), "# After\n");
        support.git(other, "add", "data"); support.git(other, "commit", "-m", "INCOMING RAW NAME");
        support.git(other, "push", "origin", "main");
        return support.git(other, "rev-parse", "HEAD");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void pullRefreshesRawNamedSourceAndStandalonePreviewWithoutAutoReload(boolean standalone) throws Exception {
        var support = new GitNetworkIntegrationTest(); support.root = directory;
        Path file = rawPath(directory);
        try (var window = support.fixture(() -> addRawFile(support))) {
            var source = open(window, file);
            PreviewTab preview = null;
            if (standalone) {
                window.ui.markdownOpenBothTabsSetting = true;
                window.ui.markdownReplaceTabOnToggleSetting = false;
                preview = window.captureStandalonePreview();
                window.await(() -> window.ui.gitAvailable);
            }
            String target = updateRemote(support);
            support.global(window, TuinkCommand.GIT_PULL_FF); support.review(window);
            assertTrue(window.ui.gitDialog.network().plan.paths().stream().anyMatch(path -> path.utf8().isEmpty()));
            support.apply(window); support.finished(window);
            if (standalone) {
                var frozen = ((DocumentPreview.ClosedSnapshot) preview.source()).subject();
                window.await(() -> frozen.source().text().lineText(0).toString().equals("# After"));
            } else window.await(() -> source.tabSession().model().getLine(0).equals("# After"));
            assertEquals("# After\n", Files.readString(file));
            assertEquals("# Different file\n", Files.readString(directory.resolve("data/raw-\ufffd.md")));
            assertEquals(target, support.git(directory, "rev-parse", "HEAD"));
        }
    }

    @Test void pullRequiresTheDirtyDocumentDecisionForARawNameAndCancelKeepsItsUndoAndDisk() throws Exception {
        var support = new GitNetworkIntegrationTest(); support.root = directory;
        Path file = rawPath(directory);
        try (var window = support.fixture(() -> addRawFile(support))) {
            var source = open(window, file); updateRemote(support);
            window.event(new TextInput("draft "));
            String head = support.git(directory, "rev-parse", "HEAD");
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            support.global(window, TuinkCommand.GIT_PULL_FF); support.review(window); support.apply(window);
            assertEquals(GitDialogs.Mode.WRITE_DIRTY, window.ui.gitDialog.mode);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertEquals("draft # Before", source.tabSession().model().getLine(0)); assertTrue(source.state().isDirty());
            assertEquals("# Before\n", Files.readString(file));
            assertEquals(head, support.git(directory, "rev-parse", "HEAD"));
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE)); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals("# Before", source.tabSession().model().getLine(0));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void stashApplyProtectsAndRefreshesRawNamedDocuments(boolean dirty) throws Exception {
        var support = new GitStashIntegrationTest(); support.root = directory;
        Path file = rawPath(directory);
        try (var window = support.fixture(() -> {
            addRawFile(support.support);
            Files.writeString(file, "# Stashed\n"); support.git("stash", "push", "-m", "RAW STASH", "--", "data");
        })) {
            var source = open(window, file);
            if (dirty) window.event(new TextInput("draft "));
            support.open(window); support.global(window, TuinkCommand.GIT_STASH_APPLY); support.review(window);
            assertTrue(window.ui.gitDialog.stash().plan.paths().stream().anyMatch(path -> path.utf8().isEmpty()));
            support.apply(window);
            if (dirty) {
                assertEquals(GitDialogs.Mode.WRITE_DIRTY, window.ui.gitDialog.mode);
                window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
                assertEquals("draft # Before", source.tabSession().model().getLine(0)); assertTrue(source.state().isDirty());
                assertEquals("# Before\n", Files.readString(file));
            } else {
                support.finished(window);
                window.await(() -> source.tabSession().model().getLine(0).equals("# Stashed"));
                assertEquals("# Stashed\n", Files.readString(file));
            }
            assertEquals("# Different file\n", Files.readString(directory.resolve("data/raw-\ufffd.md")));
        }
    }

    @ParameterizedTest @EnumSource(value = TuinkCommand.class, names = {"GIT_EXPORT_PATCH", "GIT_IGNORE", "GIT_SEARCH_CHANGED_TEXT"})
    void textFilterActionsRefuseARawNameInsteadOfDroppingItsScope(TuinkCommand command) throws Exception {
        var support = new GitNetworkIntegrationTest(); support.root = directory;
        Path file = rawPath(directory);
        try (var window = support.fixture(() -> addRawFile(support))) {
            var source = open(window, file);
            window.event(new TextInput("draft "));
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            support.global(window, command);
            assertNull(window.ui.gitDialog, "A raw filename must not become an empty whole-repository filter");
            assertTrue(window.selected().uiState().notification.message.contains("requires a UTF-8 path"),
                () -> "Expected the raw-path refusal, got: " + window.selected().uiState().notification.message);
            assertEquals("draft # Before", source.tabSession().model().getLine(0)); assertTrue(source.state().isDirty());
            assertEquals("# Before\n", Files.readString(file));
            assertEquals("# Different file\n", Files.readString(directory.resolve("data/raw-\ufffd.md")));
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
        }
    }
}
