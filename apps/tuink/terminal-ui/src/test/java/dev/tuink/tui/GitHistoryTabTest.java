package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.widget.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GitHistoryTabTest {
    private static final String VERSION = "f".repeat(64);
    private static final Target TARGET = new Target(new RepositoryBranches.Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0)), null);
    private static Page page(int offset, int size, boolean more) {
        var commits = new ArrayList<Commit>();
        for (int i = 0; i < size; i++) commits.add(new Commit(String.format("%040x", offset + i + 1), List.of(), "author", "date", "subject " + (offset + i)));
        return new Page(new PageRequest(TARGET, offset, size, offset == 0 ? "" : VERSION), commits, more, false, VERSION);
    }
    @Test void totalHistoryLimitRemainsExplicitAndNeverRequestsAnotherPage() {
        var tab = new GitHistoryTab(page(0, 200, true), 1, ignored -> {});
        var requested = new AtomicReference<PageRequest>(); tab.onMore(requested::set);
        tab.activate(tab.rowCount() - 1); assertEquals(200, requested.get().offset()); assertEquals(VERSION, requested.get().traversalVersion());
        for (int offset = 200; offset < 5000; offset += 200) tab.append(page(offset, 200, true));
        assertEquals(5000, tab.loaded()); assertTrue(tab.rowLabel(tab.rowCount() - 1).contains("History list limited"));
        requested.set(null); tab.activate(tab.rowCount() - 1); assertNull(requested.get());
        assertTrue(tab.tools().stream().noneMatch(tool -> tool.label().equals("More")));
    }
    @Test void retainedPlacementCannotActivateACommitAfterTheDatasetChangesAndBadPagesKeepTheOldList() {
        var first = page(0, 2, true); var tab = new GitHistoryTab(first, 1, ignored -> {});
        var chosen = new AtomicReference<CommitRequest>(); tab.onCommit(chosen::set);
        Rect bounds = new Rect(0, 0, 60, 12); var old = tab.prepare(bounds, true);
        tab.reset(page(0, 1, false)); old.handle(KeyStroke.of(KeyStroke.Key.ENTER), new FocusContext(true, true, FocusSpace.root(bounds)));
        assertNull(chosen.get());
        tab.append(page(3, 2, false)); assertEquals(1, tab.loaded()); assertTrue(tab.status().contains("History page changed"));
        tab.cancelled(); tab.activate(tab.selectedIndex()); assertNotNull(chosen.get());
    }
}
