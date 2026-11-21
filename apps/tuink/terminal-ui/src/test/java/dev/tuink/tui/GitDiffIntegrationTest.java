package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitDiffIntegrationTest {
    @TempDir Path directory;
    @Test void stagedDiffIsARealProjectionAndRevealsTheVersionedLineInADirtySourceWithoutSaving() throws Exception {
        try (var window = fixture()) {
            var source = window.active();
            window.command(TuinkCommand.EDIT_SELECT_ALL);
            window.event(new PasteEvent("unsaved prefix\nprefix\none\nstaged\nend", false));
            long revision = source.tabSession().model().revision();
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.git.rows().contains("Staged (1)"));
            window.command(TuinkCommand.EDIT_INSERT_NEWLINE);
            window.await(() -> window.context.activePresentation() instanceof DiffTab);
            var diff = (DiffTab) window.context.activePresentation();
            assertNull(diff.editingViewId()); assertNull(TerminalEditorApp.documentId(diff));
            assertNull(window.active()); assertEquals(1, window.context.tabs().size());
            assertNotNull(window.controller.previewFrame());
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.DOCUMENT_SAVE));
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.EDIT_UNDO));
            window.event(new TextInput("ignored")); window.event(new PasteEvent("ignored", false));
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(revision, source.tabSession().model().revision());
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.command(TuinkCommand.EDIT_COPY);
            assertTrue(window.host.clipboard.text().contains("staged")); assertTrue(window.host.clipboard.text().contains("--- HEAD:"));
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("staged"));
            window.command(TuinkCommand.EDIT_INSERT_NEWLINE); assertEquals("staged", diff.selected().text());
            window.command(TuinkCommand.SEARCH_CLOSE);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.context.activePresentation() == source);
            assertEquals(3, source.state().getCursor().line());
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertEquals("prefix\none\nstaged\nend", Files.readString(window.document));
            window.command(TuinkCommand.EDIT_UNDO);
            assertNotEquals(revision, source.tabSession().model().revision());
        }
    }
    @Test void changedSavedInputsRefuseRevealAndKeepTheDiffAndBuffer() throws Exception {
        try (var window = fixture()) {
            var source = window.active();
            window.event(new TextInput("draft "));
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.git.rows().contains("Staged (1)"));
            window.command(TuinkCommand.EDIT_INSERT_NEWLINE);
            window.await(() -> window.context.activePresentation() instanceof DiffTab);
            var diff = (DiffTab) window.context.activePresentation(); long revision = source.tabSession().model().revision();
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("staged"));
            window.command(TuinkCommand.EDIT_INSERT_NEWLINE); window.command(TuinkCommand.SEARCH_CLOSE);
            Files.writeString(window.document, "external changed\n");
            window.command(TuinkCommand.VIEW_REVEAL_SOURCE);
            window.await(() -> diff.uiState().notification != null && diff.uiState().notification.message.contains("Diff inputs changed"));
            assertSame(diff, window.context.activePresentation()); assertEquals(revision, source.tabSession().model().revision());
            assertTrue(source.state().isDirty()); assertEquals("external changed\n", Files.readString(window.document));
            window.command(TuinkCommand.TAB_CLOSE); assertSame(source, window.context.activePresentation());
        }
    }
    @Test void unstagedRowOpensTheOtherSavedComparisonAndItsSearchDoesNotEditSource() throws Exception {
        try (var window = fixture()) {
            window.event(new TextInput("draft ")); var source = window.active();
            long revision = source.tabSession().model().revision();
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.git.rows().contains("Unstaged (1)"));
            // From the staged entry: down past the next group header to the same path's unstaged entry.
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.command(TuinkCommand.EDIT_INSERT_NEWLINE);
            window.await(() -> window.context.activePresentation() instanceof DiffTab);
            var diff = (DiffTab) window.context.activePresentation();
            assertEquals(dev.tuink.project.git.RepositoryComparison.Kind.UNSTAGED, diff.snapshot.request().kind());
            assertTrue(diff.snapshot.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("prefix")));
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new PasteEvent("prefix", false));
            window.command(TuinkCommand.SEARCH_NEXT); assertEquals("prefix", diff.selected().text());
            window.command(TuinkCommand.UI_ESCAPE); window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN, KeyStroke.Modifier.ALT));
            window.event(new TextInput("not an edit")); assertEquals(revision, source.tabSession().model().revision());
        }
    }
    @Test void retainedDiffSurvivesSourceCloseButAChangedRepositoryContextRevokesReveal() throws Exception {
        try (var window = fixture()) {
            var source = window.active();
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.git.rows().contains("Staged (1)"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.context.activePresentation() instanceof DiffTab);
            var diff = (DiffTab) window.context.activePresentation();
            window.context.activatePresentation(source.presentationId()); window.frame();
            window.command(TuinkCommand.TAB_CLOSE); window.frame();
            assertTrue(window.context.presentations().contains(diff));
            assertTrue(window.context.tabs().stream().noneMatch(tab -> tab.presentationId().equals(source.presentationId())));
            window.context.activatePresentation(diff.presentationId()); window.frame();
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("staged"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.command(TuinkCommand.SEARCH_CLOSE);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.context.activePresentation() instanceof TerminalEditorApp.EditorTab);
            assertEquals(2, window.active().state().getCursor().line());
            assertFalse(window.active().state().isDirty());
            window.context.activatePresentation(diff.presentationId()); window.frame();
            window.controller.openFolder(Files.createDirectory(directory.resolve("other"))); window.frame();
            assertFalse(diff.contextCurrent);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.VIEW_REVEAL_SOURCE);
            assertSame(diff, window.context.activePresentation());
            assertTrue(diff.uiState().notification.message.contains("Repository context changed"));
        }
    }
    private EditorWindowFixture fixture() throws Exception {
        var window = new EditorWindowFixture(directory, "file.txt", false, List.of("one", "old", "end"));
        git("init", "-b", "main"); git("add", "file.txt"); git("commit", "-m", "base");
        Files.writeString(window.document, "one\nstaged\nend"); git("add", "file.txt");
        Files.writeString(window.document, "prefix\none\nstaged\nend"); return window;
    }
    private void git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments));
        var builder = new ProcessBuilder(args).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
}
