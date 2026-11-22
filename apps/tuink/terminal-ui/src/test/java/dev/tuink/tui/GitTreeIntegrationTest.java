package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitTreeIntegrationTest {
    @TempDir Path directory;
    @TempDir Path outside;
    @Test void savedTwoSideBadgesAndDeletedAncestorsPreserveSourceSelectionAndIndex() throws Exception {
        try (var window = fixture()) {
            var source = window.active(); window.event(new TextInput("draft ")); long revision = source.tabSession().model().revision();
            byte[] index = Files.readAllBytes(directory.resolve(".git/index")); String head = git("rev-parse", "HEAD");
            window.controller.openFolder(directory); window.frame(); assertTrue(window.ui.sidebar.gitTree.rows().isEmpty());
            window.command(TuinkCommand.GIT_OPEN); window.await(() -> badge(window, "both.txt").equals("[MM]"));
            assertEquals("[??]", badge(window, "untracked.txt")); assertEquals("[D]", badge(window, "deleted"));
            assertEquals("", badge(window, "clean.txt"));
            window.command(TuinkCommand.EXPLORER_FOCUS); window.ui.sidebar.maximized = SidebarState.Content.FOLDERS; window.frame();
            window.await(() -> screen(window).contains("[MM] both.txt"));
            assertTrue(window.ui.sidebar.tree.select(directory.resolve("both.txt"))); window.frame();
            var selected = window.ui.sidebar.tree.state().selectedId();
            window.await(() -> screen(window).contains("index: modified"));
            assertTrue(window.ui.sidebar.tree.snapshot().entries().stream().noneMatch(entry -> entry.path().equals(directory.resolve("deleted/file.txt"))));
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index"))); assertEquals(head, git("rev-parse", "HEAD"));
            git("add", "--", "both.txt"); window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> badge(window, "both.txt").equals("[M.]")); assertEquals(selected, window.ui.sidebar.tree.state().selectedId());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE)); window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> !source.state().isDirty() && badge(window, "clean.txt").equals("[.M]"));
            assertEquals("draft clean", Files.readString(window.document)); window.command(TuinkCommand.EDIT_UNDO);
            assertTrue(source.state().isDirty()); assertEquals("[.M]", badge(window, "clean.txt"));
        }
    }
    @Test void notesAndRootChangesCannotTransferOldMarksToAnotherTree() throws Exception {
        try (var window = fixture()) {
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> badge(window, "both.txt").equals("[MM]"));
            var filesTree = window.ui.sidebar.tree;
            var cached = window.ui.sidebar.gitTree.rows(); window.ui.sidebar.notesMode(true); window.frame();
            assertSame(filesTree, window.ui.sidebar.tree); assertEquals(cached, window.ui.sidebar.gitTree.rows());
            window.ui.sidebar.notesMode(false); window.command(TuinkCommand.EXPLORER_FOCUS); window.frame();
            window.await(() -> badge(window, "both.txt").equals("[MM]"));
            Files.writeString(outside.resolve("both.txt"), "foreign"); window.controller.openFolder(outside);
            window.await(() -> !window.ui.gitAvailable && window.ui.sidebar.gitTree.rows().isEmpty());
            assertTrue(window.ui.sidebar.gitTree.rows().isEmpty()); assertFalse(screen(window).contains("[MM]"));
            window.command(TuinkCommand.FOLDER_CLOSE); window.frame();
            assertEquals("", window.ui.sidebar.gitTree.header()); assertTrue(window.ui.sidebar.gitTree.rows().isEmpty());
        }
    }
    @Test void nestedAliasRootsReceiveOnlyTheirOwnChangesAndRemainReadableInMonochrome() throws Exception {
        init(); Path nested = Files.createDirectory(directory.resolve("nested")); Files.writeString(nested.resolve("inside.txt"), "inside");
        git("add", "."); git("commit", "-m", "nested"); Files.writeString(nested.resolve("inside.txt"), "changed");
        Files.writeString(directory.resolve("both.txt"), "outside change"); Path alias = outside.resolve("alias"); Files.createSymbolicLink(alias, nested);
        try (var window = new EditorWindowFixture(nested, "inside.txt", false, List.of("changed"))) {
            window.controller.openFolder(alias); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> window.ui.sidebar.gitTree.rows().containsKey(alias.resolve("inside.txt")));
            assertFalse(window.ui.sidebar.gitTree.rows().containsKey(alias.resolve("both.txt")));
            assertEquals("[M]", window.ui.sidebar.gitTree.rows().get(alias).badge());
            window.command(TuinkCommand.EXPLORER_FOCUS); window.ui.sidebar.maximized = SidebarState.Content.FOLDERS;
            while (window.host.theme != UiStyles.Theme.MONOCHROME) window.command(TuinkCommand.VIEW_CYCLE_THEME);
            window.await(() -> screen(window).contains("[.M] inside.txt"));
            window.ui.sidebar.tree.select(alias); window.frame();
            for (int row = 0; row < window.height; row++) {
                int col = window.screenRow(row).indexOf("[.M]");
                if (col >= 0) { var style = window.screenStyle(row, col); assertNotEquals(style.fg(), style.bg()); }
            }
            window.resize(9, 42); window.resize(24, 80); assertTrue(window.ui.sidebar.tree.reveal(alias.resolve("inside.txt")));
            window.await(() -> window.ui.sidebar.tree.selectedEntry() != null && window.ui.sidebar.tree.selectedEntry().path().equals(alias.resolve("inside.txt")));
        }
    }
    @Test void realMergeConflictsKeepAVisibleTextMarker() throws Exception {
        init(); Files.writeString(directory.resolve("conflict.txt"), "base\n"); git("add", "."); git("commit", "-m", "base conflict");
        git("checkout", "-b", "topic"); Files.writeString(directory.resolve("conflict.txt"), "topic\n"); git("commit", "-am", "topic");
        git("checkout", "main"); Files.writeString(directory.resolve("conflict.txt"), "main\n"); git("commit", "-am", "main");
        assertEquals(1, command("merge", "topic").exit());
        try (var window = new EditorWindowFixture(directory, "clean.txt", false, List.of("clean"))) {
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            window.await(() -> badge(window, "conflict.txt").equals("[!!]"));
            window.command(TuinkCommand.EXPLORER_FOCUS); window.ui.sidebar.maximized = SidebarState.Content.FOLDERS; window.frame();
            window.await(() -> screen(window).contains("[!!] conflict.txt"));
        }
    }
    private EditorWindowFixture fixture() throws Exception {
        init(); Files.writeString(directory.resolve("both.txt"), "index"); git("add", "both.txt"); Files.writeString(directory.resolve("both.txt"), "disk");
        Files.delete(directory.resolve("deleted/file.txt")); Files.writeString(directory.resolve("untracked.txt"), "new");
        return new EditorWindowFixture(directory, "clean.txt", false, List.of("clean"));
    }
    private void init() throws Exception {
        Files.writeString(directory.resolve("clean.txt"), "clean"); Files.writeString(directory.resolve("both.txt"), "base");
        Files.createDirectories(directory.resolve("deleted")); Files.writeString(directory.resolve("deleted/file.txt"), "deleted");
        git("init", "-b", "main"); git("add", "."); git("commit", "-m", "base");
    }
    private static String badge(EditorWindowFixture window, String relative) {
        var value = window.ui.sidebar.gitTree.rows().get(window.document.getParent().resolve(relative)); return value == null ? "" : value.badge();
    }
    private static String screen(EditorWindowFixture window) { var text = new StringBuilder(); for (int row = 0; row < window.height; row++) text.append(window.screenRow(row)).append('\n'); return text.toString(); }
    private record Result(int exit, String text) {}
    private String git(String... arguments) throws Exception { var result = command(arguments); assertEquals(0, result.exit(), result.text()); return result.text(); }
    private Result command(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + outside.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", outside.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); return new Result(process.exitValue(), text);
    }
}
