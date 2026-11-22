package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitPaletteHistoryIntegrationTest {
    @TempDir Path directory;
    @Test void localAllRemoteAllAndTagsUseOneNarrowTreeWithoutEditingSourceOrGit() throws Exception {
        try (var window = fixture()) {
            String base = git("rev-parse", "HEAD").strip(), tree = git("rev-parse", "HEAD^{tree}").strip();
            String local = git("commit-tree", tree, "-p", base, "-m", "LOCAL_ONLY").strip();
            String remote = git("commit-tree", tree, "-p", base, "-m", "REMOTE_ONLY").strip();
            String tagged = git("commit-tree", tree, "-m", "TAG_ONLY").strip();
            git("update-ref", "refs/heads/topic", local); git("update-ref", "refs/remotes/origin/main", remote); git("tag", "-a", "v1", "-m", "version", tagged);
            var source = window.active(); window.event(new TextInput("draft "));
            long revision = source.tabSession().model().revision(); byte[] index = Files.readAllBytes(directory.resolve(".git/index"));
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_BRANCHES);
            var browser = window.ui.sidebar.branches;
            window.await(() -> browser.tree.catalog() != null && !browser.loading() && !browser.catalogRequested());
            assertEquals(30, window.ui.sidebar.preferredWidth);
            select(window, row -> row.kind() == GitHistoryTree.Kind.SOURCE && row.source().group() == GitHistoryTree.Group.LOCAL && row.source().all());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(browser.tree.selectedRow().source(), browser.tree.active(), screen(window));
            window.await(() -> browser.tree.loaded() == 2);
            assertTrue(subjects(browser).contains("LOCAL_ONLY")); assertFalse(subjects(browser).contains("REMOTE_ONLY"));
            select(window, row -> row.kind() == GitHistoryTree.Kind.COMMIT && row.commit().commit().subject().equals("LOCAL_ONLY"));
            click(window, row -> row.kind() == GitHistoryTree.Kind.GROUP && row.group() == GitHistoryTree.Group.REMOTE);
            click(window, row -> row.kind() == GitHistoryTree.Kind.SOURCE && row.source().group() == GitHistoryTree.Group.REMOTE && row.source().all());
            window.await(() -> subjects(browser).contains("REMOTE_ONLY"));
            assertFalse(subjects(browser).contains("LOCAL_ONLY")); assertFalse(subjects(browser).contains("TAG_ONLY"));
            click(window, row -> row.kind() == GitHistoryTree.Kind.SOURCE && row.source().group() == GitHistoryTree.Group.LOCAL && row.source().all());
            window.await(() -> !browser.tree.reading() && subjects(browser).contains("LOCAL_ONLY"));
            assertEquals("LOCAL_ONLY", browser.tree.selectedRow().commit().commit().subject());
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_LEFT));
            select(window, row -> row.kind() == GitHistoryTree.Kind.GROUP && row.group() == GitHistoryTree.Group.TAGS);
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT));
            select(window, row -> row.kind() == GitHistoryTree.Kind.SOURCE && row.source().group() == GitHistoryTree.Group.TAGS);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> subjects(browser).contains("TAG_ONLY"));
            select(window, row -> row.kind() == GitHistoryTree.Kind.COMMIT && row.commit().commit().subject().equals("TAG_ONLY"));
            assertEquals(1, browser.tree.loaded()); assertTrue(screen(window).contains("[v1]"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof GitHistoryTab);
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertArrayEquals(index, Files.readAllBytes(directory.resolve(".git/index"))); assertEquals(base, git("rev-parse", "HEAD").strip());
            assertEquals(30, window.ui.sidebar.preferredWidth);
        }
    }
    @Test void threeLanesFillTheLeftIndentAndFourLanesMoveOnlyTheCommitText() throws Exception {
        try (var window = fixture()) {
            String base = git("rev-parse", "HEAD").strip(), tree = git("rev-parse", "HEAD^{tree}").strip();
            var parents = new ArrayList<String>();
            for (int i = 0; i < 3; i++) parents.add(git("commit-tree", tree, "-p", base, "-m", "parent" + i).strip());
            String merge = git("commit-tree", tree, "-p", parents.get(0), "-p", parents.get(1), "-p", parents.get(2), "-m", "MERGE_THREE").strip();
            git("update-ref", "refs/heads/main", merge);
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_HISTORY);
            var browser = window.ui.sidebar.branches;
            window.await(() -> subjects(browser).contains("MERGE_THREE"));
            assertEquals(6, textColumn(window, "MERGE_THREE")); assertEquals(30, window.ui.sidebar.preferredWidth);
            String four = git("commit-tree", tree, "-p", merge, "-p", parents.get(0), "-p", parents.get(1), "-p", parents.get(2), "-m", "MERGE_FOUR").strip();
            git("update-ref", "refs/heads/main", four); window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> subjects(browser).contains("MERGE_FOUR"));
            assertEquals(8, textColumn(window, "MERGE_FOUR")); assertEquals(30, window.ui.sidebar.preferredWidth);
            select(window, row -> row.kind() == GitHistoryTree.Kind.COMMIT && row.commit().commit().objectId().equals(four));
            int nodeRow = java.util.stream.IntStream.range(0, window.height).filter(y -> window.screenRow(y).indexOf("MERGE_FOUR") == 8).findFirst().orElseThrow();
            assertEquals(window.host.styles.windows().sidebarSelectedFocused(), window.screenStyle(nodeRow, 8));
            assertEquals(window.screenStyle(nodeRow, 8), window.screenStyle(nodeRow + 1, 8));
            String selected = browser.tree.selectedRow().key();
            window.event(new TextInput("s"));
            window.await(() -> !browser.tree.reading() && browser.tree.order() == RepositoryHistory.Order.CHRONOLOGICAL && subjects(browser).contains("MERGE_FOUR"));
            assertEquals(selected, browser.tree.selectedRow().key()); assertEquals(8, textColumn(window, "MERGE_FOUR"));
            window.event(KeyStroke.of(KeyStroke.Key.F8)); window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.resize(9, 34); window.resize(32, 100);
            assertEquals(8, textColumn(window, "MERGE_FOUR"));
            assertEquals(30, window.ui.sidebar.preferredWidth);
        }
    }
    private EditorWindowFixture fixture() throws Exception {
        var window = new EditorWindowFixture(directory, "file.txt", false, List.of("original"));
        window.resize(32, 100); git("init", "-b", "main"); git("add", "."); git("commit", "-m", "BASE"); return window;
    }
    private static Set<String> subjects(GitBranchesPanel panel) {
        var result = new HashSet<String>();
        for (var row : panel.tree.rows()) if (row.kind() == GitHistoryTree.Kind.COMMIT) result.add(row.commit().commit().subject());
        return result;
    }
    private static int textColumn(EditorWindowFixture window, String text) {
        for (int y = 0; y < window.height; y++) {
            int column = window.screenRow(y).indexOf(text);
            if (column >= 0 && column < 30) return column;
        }
        fail(screen(window)); return -1;
    }
    private static void select(EditorWindowFixture window, Predicate<GitHistoryTree.Row> predicate) {
        var browser = window.ui.sidebar.branches;
        int target = java.util.stream.IntStream.range(0, browser.tree.rows().size()).filter(i -> predicate.test(browser.tree.rows().get(i))).findFirst().orElseThrow();
        window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
        for (int i = 0; browser.tree.selectedIndex() < target && i < browser.tree.rows().size(); i++) window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(target, browser.tree.selectedIndex());
    }
    private static void click(EditorWindowFixture window, Predicate<GitHistoryTree.Row> predicate) {
        var panel = window.ui.sidebar.branches;
        int index = java.util.stream.IntStream.range(0, panel.tree.rows().size()).filter(i -> predicate.test(panel.tree.rows().get(i))).findFirst().orElseThrow();
        panel.tree.position(panel.tree.selectedIndex(), index);
        window.frame();
        var bounds = window.ui.sidebar.placement.branches().bounds();
        int y = bounds.y() + 1 + (panel.placement.field == null ? 0 : 1) + index - panel.tree.firstVisible();
        assertTrue(y >= bounds.y() && y < bounds.bottomExclusive(), screen(window));
        int x = bounds.x() + (panel.tree.rows().get(index).kind() == GitHistoryTree.Kind.GROUP ? 0 : 2);
        window.pointer(PointerEvent.Kind.PRESS, y, x); window.pointer(PointerEvent.Kind.RELEASE, y, x);
    }
    private static String screen(EditorWindowFixture window) {
        var text = new StringBuilder(); for (int i = 0; i < window.height; i++) text.append(window.screenRow(i)).append('\n'); return text.toString();
    }
    private String git(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks"))); command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
