package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitHistoryIntegrationTest {
    @TempDir Path directory;
    @TempDir Path outside;
    @Test void commitDiffAndHistoricalTextShareReadOnlyCommandsAndPreserveDirtySourceAndUndo() throws Exception {
        try (var window = fixture()) {
            var source = window.active(); window.event(new TextInput("draft "));
            long revision = source.tabSession().model().revision(); byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            String head = git("rev-parse", "HEAD"), disk = Files.readString(window.document);
            var history = openHistory(window);
            assertTrue(window.controller.activeSurface().capabilities().activate()); assertFalse(window.controller.activeSurface().capabilities().revealSource());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> history.rowLabel(0).startsWith("Commit:"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof DiffTab);
            var diff = (DiffTab) window.selected(); assertInstanceOf(RepositoryHistory.FileDiff.class, diff.subject);
            assertTrue(diff.subject.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("committed value")));
            window.command(TuinkCommand.TAB_CLOSE); assertSame(history, window.selected());
            window.event(new TextInput("v")); window.await(() -> window.selected() instanceof GitRevisionTab);
            var historical = (GitRevisionTab) window.selected(); assertEquals(head.strip(), historical.version.commitObject());
            assertNull(historical.editingViewId()); assertNull(TerminalEditorApp.documentId(historical)); assertEquals(1, window.context.tabs().size());
            assertTrue(screen(window).contains("Historical file")); assertTrue(screen(window).contains("Path: file.txt"));
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.DOCUMENT_SAVE));
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.EDIT_UNDO));
            assertFalse(window.controller.activeSurface().allows(TuinkCommand.VIEW_REVEAL_SOURCE));
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.command(TuinkCommand.EDIT_COPY);
            assertEquals("committed value\nend", window.host.clipboard.text());
            window.event(new TextInput("ignored")); window.event(new PasteEvent("ignored", false)); window.command(TuinkCommand.EDIT_UNDO);
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("committed value")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.command(TuinkCommand.SEARCH_CLOSE); window.command(TuinkCommand.EDIT_COPY);
            assertEquals("committed value", window.host.clipboard.text());
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertEquals(disk, Files.readString(window.document)); assertEquals(head, git("rev-parse", "HEAD"));
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index")));
            window.command(TuinkCommand.TAB_CLOSE); window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertSame(history, window.selected()); assertTrue(history.rowLabel(0).startsWith("History:"));
            window.command(TuinkCommand.TAB_CLOSE); assertSame(source, window.selected());
            window.command(TuinkCommand.EDIT_UNDO); assertNotEquals(revision, source.tabSession().model().revision());
        }
    }
    @Test void selectedBranchHistoryRejectsMovedRefsAndRefreshPinsTheNewTip() throws Exception {
        try (var window = fixture()) {
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_BRANCHES);
            window.await(() -> window.ui.sidebar.git.selectionStatus().contains("committed"));
            window.event(new TextInput("topic")); window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.ALT));
            window.await(() -> window.selected() instanceof GitHistoryTab);
            var history = (GitHistoryTab) window.selected(); assertEquals("topic", history.target().branch().name());
            assertTrue(history.status().contains(history.target().objectId()));
            String main = git("rev-parse", "main").strip(); git("update-ref", "refs/heads/topic", main);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> history.status().contains("Selected branch changed"));
            assertTrue(history.rowLabel(0).startsWith("History:")); window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> history.target().objectId().equals(main));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> history.rowLabel(0).startsWith("Commit:"));
            window.controller.openFolder(outside); window.frame();
            window.event(new TextInput("v")); assertSame(history, window.selected()); assertTrue(history.status().contains("context changed"));
        }
    }
    @Test void moreLoadsTheNextPageAndBackAndVersionButtonsUseRealMouseRouting() throws Exception {
        init(); String tree = git("rev-parse", "HEAD^{tree}").strip(), parent = git("rev-parse", "HEAD").strip();
        for (int i = 0; i < 102; i++) parent = git("commit-tree", tree, "-p", parent, "-m", "page commit " + i).strip();
        git("update-ref", "refs/heads/main", parent);
        try (var window = new EditorWindowFixture(directory, "file.txt", false, List.of("committed value", "end"))) {
            var history = openHistory(window); assertEquals(100, history.loaded());
            window.command(TuinkCommand.CURSOR_DOCUMENT_END); assertEquals(history.rowCount() - 1, history.selectedIndex());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> history.loaded() == 104);
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> history.rowLabel(0).startsWith("Commit:"));
            click(window, "[Back]"); assertTrue(history.rowLabel(0).startsWith("History:"));
            // The last original commit changes the file; Find locates it among the loaded commits.
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("committed subject")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.command(TuinkCommand.SEARCH_CLOSE); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> history.rowLabel(0).startsWith("Commit:") && history.status().contains("V version"));
            click(window, "[Version]"); window.await(() -> window.selected() instanceof GitRevisionTab);
            window.resize(8, 36); assertNotNull(window.controller.previewFrame()); window.resize(24, 80);
            assertEquals("committed value\nend", ((GitRevisionTab) window.selected()).copyAll());
        }
    }
    private EditorWindowFixture fixture() throws Exception {
        init(); git("checkout", "-b", "topic"); Files.writeString(directory.resolve("topic-only"), "topic");
        git("add", "."); git("commit", "-m", "topic subject"); git("checkout", "main");
        return new EditorWindowFixture(directory, "file.txt", false, List.of("committed value", "end"));
    }
    private void init() throws Exception {
        Files.writeString(directory.resolve("file.txt"), "base value\nend"); git("init", "-b", "main"); git("add", "."); git("commit", "-m", "base subject");
        Files.writeString(directory.resolve("file.txt"), "committed value\nend"); git("add", "."); git("commit", "-m", "committed subject");
    }
    private GitHistoryTab openHistory(EditorWindowFixture window) throws Exception {
        window.controller.openFolder(directory); window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.ALT));
        window.await(() -> window.selected() instanceof GitHistoryTab); return (GitHistoryTab) window.selected();
    }
    private static void click(EditorWindowFixture window, String label) {
        for (int row = 0; row < window.height; row++) {
            int column = window.screenRow(row).indexOf(label);
            if (column >= 0) { window.pointer(PointerEvent.Kind.PRESS, row, column + 1); window.pointer(PointerEvent.Kind.RELEASE, row, column + 1); return; }
        }
        fail("No visible button " + label + "\n" + screen(window));
    }
    private static String screen(EditorWindowFixture window) {
        var rows = new StringBuilder(); for (int i = 0; i < window.height; i++) rows.append(window.screenRow(i)).append('\n'); return rows.toString();
    }
    private String git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), text); return text;
    }
}
