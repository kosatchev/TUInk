package dev.tuink.tui;

import dev.tuink.editor.diff.TextComparison;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

class GitDiffFilesTest {
    private static String oid(int n) { return "%040x".formatted(n); }
    static RepositoryHistory.CommitFiles files(int count) {
        var context = new RepositoryBranches.Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", oid(9), "", 0, 0));
        var target = new RepositoryHistory.Target(context, null);
        var commit = new RepositoryHistory.Commit(oid(9), List.of(oid(8)), "Author", "Date", "subject");
        var page = new RepositoryHistory.Page(RepositoryHistory.PageRequest.first(target), List.of(commit), false, false, "f".repeat(64));
        var changes = new ArrayList<RepositoryBranches.Change>();
        for (int i = 0; i < count; i++) {
            var path = new GitPath(("file-" + i + ".txt").getBytes(StandardCharsets.UTF_8));
            changes.add(new RepositoryBranches.Change(RepositoryBranches.ChangeKind.MODIFIED, path, path, "100644", "100644", oid(1), oid(2)));
        }
        return new RepositoryHistory.CommitFiles(new RepositoryHistory.CommitRequest(page, commit), oid(8), List.of(oid(8)), changes, false);
    }
    private static RepositoryHistory.FileDiff diff(GitDiffFiles.Input input, int count) {
        var request = ((GitDiffFiles.Commit) input).request();
        var rows = new ArrayList<TextComparison.Row>();
        rows.add(new TextComparison.Row('h', -1, -1, -1, "--- Parent"));
        rows.add(new TextComparison.Row('h', -1, -1, -1, "+++ Commit"));
        rows.add(new TextComparison.Row('@', -1, -1, -1, "@@ -1,1 +1," + count + " @@"));
        rows.add(new TextComparison.Row('-', 0, -1, -1, "old"));
        for (int i = 0; i < count; i++) rows.add(new TextComparison.Row('+', -1, i, -1, "new " + i));
        return new RepositoryHistory.FileDiff(request, new TextComparison(rows, List.of(2), false, ""));
    }
    @Test void independentExpansionsQueueReadsAndLateRepliesCannotOverwriteANewRequest() {
        var view = GitDiffFiles.commit(files(2));
        view.toggle(view.header(0), true); var first = view.takeRequest();
        view.toggle(view.header(1), true);
        assertTrue(view.current(first)); assertTrue(view.requested());
        view.accept(first, diff(first.input(), 2)); assertFalse(view.current(first));
        var second = view.takeRequest(); assertEquals(1, second.file());
        view.collapse(view.header(1)); view.expand(view.header(1), true); var replacement = view.takeRequest();
        view.accept(second, diff(second.input(), 3)); view.failure(second, "obsolete error");
        assertTrue(view.current(replacement)); assertNull(view.diff(view.header(1)));
        view.accept(replacement, diff(replacement.input(), 4));
        assertNotNull(view.diff(view.header(0))); assertNotNull(view.diff(view.header(1)));
        assertEquals(2, view.rows().stream().filter(row -> row.kind() == GitDiffFiles.Kind.FILE && row.text().startsWith("▾")).count());
    }
    @Test void expandedDiffsHaveABoundAndCollapsedContentCanBeEvictedWithoutLosingTheFileList() {
        var view = GitDiffFiles.commit(files(GitDiffFiles.MAX_LOADED_FILES + 1));
        for (int i = 0; i <= GitDiffFiles.MAX_LOADED_FILES; i++) {
            view.expand(view.header(i), true); var load = view.takeRequest(); view.accept(load, diff(load.input(), 1));
        }
        int last = GitDiffFiles.MAX_LOADED_FILES;
        assertTrue(view.status(view.header(last)).contains("Diff view limit"));
        assertNotNull(view.diff(view.header(0)));
        view.collapse(view.header(0)); view.retry(view.header(last), true);
        var load = view.takeRequest(); view.accept(load, diff(load.input(), 1));
        assertNotNull(view.diff(view.header(last))); assertNull(view.diff(view.header(0)));
        assertEquals(last + 1, view.rows().stream().filter(row -> row.kind() == GitDiffFiles.Kind.FILE).count());
        view.expand(view.header(0), true); assertTrue(view.requested());
    }
    @Test void asyncInsertionAboveTheViewportKeepsTheSelectedLineAndTopVisibleLine() {
        var value = files(2); var request = new RepositoryHistory.FileRequest(value, value.changes().get(1));
        var initial = diff(new GitDiffFiles.Commit(request), 60);
        var tab = new DiffTab(initial, 1, ignored -> {}, ignored -> {});
        var view = tab.diffFiles(); Rect bounds = new Rect(0, 0, 70, 12);
        tab.prepare(bounds, true);
        int index = java.util.stream.IntStream.range(0, view.size()).filter(i -> {
            var row = view.content(i); return row != null && row.text().equals("new 30");
        }).findFirst().orElseThrow();
        tab.select(index); var prepared = tab.prepare(bounds, true);
        String selected = view.row(tab.selectedIndex()).key();
        String top = view.row(prepared.list.state().firstVisibleIndex()).key();
        view.expand(view.header(0), true); var load = view.takeRequest(); view.accept(load, diff(load.input(), 100));
        var after = tab.prepare(bounds, true);
        assertEquals(selected, view.row(tab.selectedIndex()).key());
        assertEquals(top, view.row(after.list.state().firstVisibleIndex()).key());
        assertEquals(2, view.rows().stream().filter(row -> row.kind() == GitDiffFiles.Kind.FILE && row.text().startsWith("▾")).count());
    }
    @Test void stalePlacedInputCannotToggleAnotherFileAfterAnExpansionChangesTheRows() {
        var value = files(2);
        var initial = diff(new GitDiffFiles.Commit(new RepositoryHistory.FileRequest(value, value.changes().getFirst())), 2);
        var tab = new DiffTab(initial, 1, ignored -> {}, ignored -> {});
        Rect bounds = new Rect(0, 0, 70, 14); var stale = tab.prepare(bounds, true);
        tab.activate(tab.selectedIndex()); assertFalse(tab.rowLabel(tab.selectedIndex()).startsWith("▾"));
        stale.handle(KeyStroke.of(KeyStroke.Key.ENTER), new FocusContext(true, true, FocusSpace.root(bounds)));
        assertTrue(tab.rowLabel(tab.selectedIndex()).startsWith("▸"));
    }
}
