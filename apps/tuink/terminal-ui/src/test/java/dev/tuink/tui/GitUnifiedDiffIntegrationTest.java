package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitUnifiedDiffIntegrationTest {
    @TempDir Path directory;

    @Test void multipleCommitFilesExpandInOneTabWithColorsAndPreserveSourceUndoIndexAndHead() throws Exception {
        init();
        byte[] index = Files.readAllBytes(directory.resolve(".git/index")); String head = git("rev-parse", "HEAD");
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("a new", ""))) {
            window.resize(38, 120); var source = window.active(); window.event(new TextInput("draft "));
            long revision = source.tabSession().model().revision();
            var tab = open(window); var view = tab.diffFiles();
            int count = window.context.presentations().size();
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> view.diff(view.header(0)) != null);
            find(window, "b.txt"); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> view.diff(view.header(1)) != null);
            assertSame(tab, window.selected()); assertEquals(count, window.context.presentations().size());
            assertEquals(2, view.rows().stream().filter(row -> row.kind() == GitDiffFiles.Kind.FILE && row.text().startsWith("▾")).count());
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            int added = row(window, "+ a new"), removed = row(window, "- a old");
            int addColumn = window.screenRow(added).indexOf("a new"), removeColumn = window.screenRow(removed).indexOf("a old");
            assertNotEquals(window.screenStyle(added, addColumn).fg(), window.screenStyle(removed, removeColumn).fg());
            assertNotEquals(window.host.styles.windows().sidebarBody().bg(), window.screenStyle(added, addColumn).bg());
            while (window.host.theme != UiStyles.Theme.MONOCHROME) window.command(TuinkCommand.VIEW_CYCLE_THEME);
            assertEquals(window.screenStyle(added, addColumn).fg(), window.screenStyle(removed, removeColumn).fg());
            assertEquals(window.host.styles.windows().sidebarBody().bg(), window.screenStyle(added, addColumn).bg());
            window.resize(10, 42); window.resize(38, 120);
            assertEquals(2, view.rows().stream().filter(value -> value.kind() == GitDiffFiles.Kind.FILE && value.text().startsWith("▾")).count());
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index"))); assertEquals(head, git("rev-parse", "HEAD"));
            assertEquals("a new\n", Files.readString(directory.resolve("a.txt")));
            window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("a new", ""), source.tabSession().model().snapshotLines());
        }
    }
    @Test void disclosureMouseCollapsesOnlyItsFileAndMovedHeadIsAnInlineErrorForTheOtherFile() throws Exception {
        init();
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("a new", ""))) {
            window.resize(38, 120); var tab = open(window); var view = tab.diffFiles();
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> view.diff(view.header(0)) != null);
            find(window, "b.txt"); window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> view.diff(view.header(1)) != null);
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            int y = row(window, "▾ M a.txt"); int x = window.screenRow(y).indexOf("▾ M a.txt");
            window.pointer(PointerEvent.Kind.PRESS, y, x); window.pointer(PointerEvent.Kind.RELEASE, y, x);
            assertTrue(view.row(view.header(0)).text().startsWith("▸"));
            assertTrue(view.row(view.header(1)).text().startsWith("▾"));
            assertSame(tab, window.selected());
            git("update-ref", "refs/heads/main", git("rev-parse", "HEAD~1").strip());
            find(window, "new.txt"); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            int file = java.util.stream.IntStream.range(0, view.size()).filter(i -> {
                var r = view.row(i); return r.kind() == GitDiffFiles.Kind.FILE && r.text().contains("new.txt");
            }).map(i -> view.row(i).file()).findFirst().orElseThrow();
            window.await(() -> view.status(view.header(file)).contains("HEAD changed"));
            assertNotNull(view.diff(view.header(1))); assertNull(view.diff(view.header(file)));
            assertSame(tab, window.selected());
        }
    }
    private GitHistoryTab open(EditorWindowFixture window) throws Exception {
        window.controller.openFolder(directory); window.command(TuinkCommand.GIT_HISTORY);
        var tree = window.ui.sidebar.branches.tree;
        window.await(() -> tree.active() != null && tree.loaded() > 0 && !tree.reading());
        window.event(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.selected() instanceof GitHistoryTab);
        return (GitHistoryTab) window.selected();
    }
    private static void find(EditorWindowFixture window, String text) {
        window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput(text));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.command(TuinkCommand.SEARCH_CLOSE);
    }
    private static int row(EditorWindowFixture window, String text) {
        int left = window.ui.sidebar.preferredWidth;
        for (int y = 0; y < window.height; y++) if (window.screenRow(y).indexOf(text, left) >= 0) return y;
        fail(screen(window)); return -1;
    }
    private static String screen(EditorWindowFixture window) {
        var text = new StringBuilder(); for (int i = 0; i < window.height; i++) text.append(window.screenRow(i)).append('\n'); return text.toString();
    }
    private void init() throws Exception {
        git("init", "-b", "main"); Files.writeString(directory.resolve("a.txt"), "a old\n");
        Files.writeString(directory.resolve("b.txt"), "b old\n"); Files.writeString(directory.resolve("legacy.txt"), "removed\n");
        git("add", "."); git("commit", "-m", "BASE");
        Files.writeString(directory.resolve("a.txt"), "a new\n"); Files.writeString(directory.resolve("b.txt"), "b new\n");
        git("rm", "legacy.txt"); Files.writeString(directory.resolve("new.txt"), "added\n"); git("add", "."); git("commit", "-m", "CHANGES");
    }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks"))); command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
