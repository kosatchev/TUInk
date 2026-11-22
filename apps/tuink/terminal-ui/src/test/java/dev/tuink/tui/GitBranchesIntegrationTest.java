package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitBranchesIntegrationTest {
    @TempDir Path directory;
    @TempDir Path outside;
    @Test void branchKeysOpenTheSharedDiffAndPreserveTheDirtySourceIndexAndHead() throws Exception {
        try (var window = fixture()) {
            var source = window.active(); window.event(new TextInput("draft "));
            long revision = source.tabSession().model().revision();
            byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            String head = git("symbolic-ref", "HEAD");
            openBranches(window); window.event(new TextInput("topic"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.event(new TextInput("c"));
            window.await(() -> screen(window).contains("Base:") && screen(window).contains("main-only"));
            assertTrue(screen(window).contains("Between tips"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof DiffTab);
            var diff = (DiffTab) window.selected();
            assertInstanceOf(RepositoryBranches.FileDiff.class, diff.subject); assertNull(diff.subject.source());
            assertNull(diff.editingViewId()); assertNull(diff.snapshot); assertEquals(1, window.context.tabs().size());
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.DOCUMENT_SAVE));
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.EDIT_UNDO));
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.command(TuinkCommand.EDIT_COPY);
            assertTrue(window.host.clipboard.text().contains("topic value"));
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("topic value"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); assertEquals("topic value", diff.selected().text());
            window.command(TuinkCommand.SEARCH_CLOSE);
            window.event(new TextInput("ignored")); window.event(new PasteEvent("ignored", false));
            window.command(TuinkCommand.EDIT_UNDO); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertSame(diff, window.selected()); assertEquals(revision, source.tabSession().model().revision());
            assertTrue(source.state().isDirty()); assertEquals("base value", Files.readString(window.document));
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index"))); assertEquals(head, git("symbolic-ref", "HEAD"));
        }
    }
    @Test void modesBackFilterAndNotesShareTheBrowserWithoutChangingFilesOrSearchPreferences() throws Exception {
        try (var window = fixture()) {
            openBranches(window); window.event(new TextInput("topic"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.event(new TextInput("b"));
            window.await(() -> screen(window).contains("From merge base") && screen(window).contains("Base:"));
            assertTrue(branchesScreen(window).contains("common.txt")); assertFalse(branchesScreen(window).contains("main-only"));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertEquals("topic", window.ui.sidebar.branches.filter.text());
            assertTrue(window.ui.sidebar.branches.selectionStatus().startsWith("topic ·"));
            window.command(TuinkCommand.SEARCH_OPEN); assertTrue(window.ui.sidebar.branches.filterFocused);
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.event(new TextInput("missing"));
            assertTrue(screen(window).contains("No matching branches"));
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.event(new PasteEvent("topic", false));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.event(new TextInput("c"));
            window.await(() -> screen(window).contains("Between tips") && screen(window).contains("main-only"));
            window.ui.sidebar.notesMode(true); window.frame();
            window.ui.sidebar.activate(SidebarState.Content.GIT_BRANCHES); window.frame();
            assertTrue(screen(window).contains("main-only"));
            window.ui.sidebar.notesMode(false); window.command(TuinkCommand.GIT_OPEN);
            assertEquals(SidebarState.Content.GIT, window.ui.sidebar.content); assertTrue(screen(window).contains("Working tree clean"));
        }
    }
    @Test void movedSelectedRefRefusesFileOpeningAndRefreshRebuildsTheCatalog() throws Exception {
        try (var window = fixture()) {
            openBranches(window); window.event(new TextInput("topic")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.event(new TextInput("c"));
            window.await(() -> screen(window).contains("Base:"));
            git("update-ref", "refs/heads/topic", git("rev-parse", "main").strip());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.ui.sidebar.branches.selectionStatus().contains("Selected branch changed"));
            assertFalse(window.selected() instanceof DiffTab);
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> window.ui.sidebar.branches.selectionStatus().contains("main commit"));
            window.event(new TextInput("c"));
            window.await(() -> screen(window).contains("No changed files"));
            window.controller.openFolder(outside);
            window.await(() -> !window.ui.gitAvailable && !window.ui.sidebar.order().contains(SidebarState.Content.GIT_BRANCHES));
            assertEquals("", window.ui.sidebar.branches.filter.text());
        }
    }
    private EditorWindowFixture fixture() throws Exception {
        var window = new EditorWindowFixture(directory, "common.txt", false, List.of("base value"));
        git("init", "-b", "main"); git("add", "common.txt"); git("commit", "-m", "base"); git("branch", "topic");
        Files.writeString(directory.resolve("main-only"), "main\n"); git("add", "."); git("commit", "-m", "main commit");
        git("checkout", "topic"); Files.writeString(window.document, "topic value");
        Files.writeString(directory.resolve("topic-only"), "topic\n"); git("add", "."); git("commit", "-m", "topic commit");
        git("checkout", "main"); return window;
    }
    private void openBranches(EditorWindowFixture window) throws Exception {
        window.resize(64, 120);
        window.controller.openFolder(directory); window.event(KeyStroke.of(KeyStroke.Key.K, KeyStroke.Modifier.ALT));
        window.await(() -> window.ui.sidebar.branches.selectionStatus().contains("main commit"));
        assertEquals(SidebarState.Content.GIT_BRANCHES, window.ui.sidebar.content); assertTrue(screen(window).contains("Local")); assertTrue(screen(window).contains("Remote"));
    }
    private static String screen(EditorWindowFixture window) {
        var rows = new StringBuilder(); for (int i = 0; i < window.height; i++) rows.append(window.screenRow(i)).append('\n'); return rows.toString();
    }
    private static String branchesScreen(EditorWindowFixture window) {
        var bounds = window.ui.sidebar.placement.branches().bounds();
        var rows = new StringBuilder();
        for (int y = bounds.y(); y < bounds.bottomExclusive(); y++)
            rows.append(window.screenRow(y), bounds.x(), bounds.rightExclusive()).append('\n');
        return rows.toString();
    }
    private String git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
