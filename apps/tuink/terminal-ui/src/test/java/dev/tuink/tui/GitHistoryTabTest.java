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
    @Test void graphNavigationSkipsConnectorsAndCopyAndFindRetainCommitText() {
        var merge = new Commit("a".repeat(40), List.of("b".repeat(40), "c".repeat(40)), "A", "D", "merge subject");
        var left = new Commit("b".repeat(40), List.of("d".repeat(40)), "A", "D", "left subject");
        var right = new Commit("c".repeat(40), List.of("d".repeat(40)), "A", "D", "right subject");
        var root = new Commit("d".repeat(40), List.of(), "A", "D", "base");
        var tab = new GitHistoryTab(new Page(PageRequest.first(TARGET), List.of(merge, left, right, root), false, false, VERSION), 1, ignored -> {});
        assertTrue(tab.rowLabel(3).contains("●")); assertTrue(tab.rowLabel(3).contains("[HEAD → main]"));
        var chosen = new AtomicReference<CommitRequest>(); tab.onCommit(chosen::set);
        Rect bounds = new Rect(0, 0, 100, 20); var focus = new FocusContext(true, true, FocusSpace.root(bounds));
        tab.prepare(bounds, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), focus);
        tab.activate(tab.selectedIndex()); assertEquals(left, chosen.get().commit());
        tab.prepare(bounds, true).handle(KeyStroke.of(KeyStroke.Key.ARROW_DOWN), focus);
        tab.activate(tab.selectedIndex()); assertEquals(right, chosen.get().commit());
        tab.query.set("merge subject"); tab.find(false); tab.activate(tab.selectedIndex()); assertEquals(merge, chosen.get().commit());
        assertFalse(tab.copyAll().contains("●")); assertFalse(tab.copyAll().contains("│"));
        assertTrue(tab.copyAll().contains("right subject"));
        tab.prepare(new Rect(0, 0, 12, 6), true); assertTrue(tab.rowLabel(3).contains("merge subject"));
        var scope = new AtomicReference<Target>(); tab.onScope(scope::set); tab.extraInput(new dev.tuiframe.input.TextInput("a"));
        assertEquals(Scope.ALL_BRANCHES, scope.get().scope());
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
    @Test void commitRowsRetainBoundedHorizontalKeyboardAndWheelScrolling() {
        try (var tab = new GitHistoryTab(page(0, 1, false), 1, ignored -> {})) {
            var bounds = new Rect(0, 0, 20, 8); tab.prepare(bounds, true);
            tab.scroll(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT)); assertTrue(tab.horizontalOffset() > 0);
            tab.scroll(KeyStroke.of(KeyStroke.Key.ARROW_LEFT)); assertEquals(0, tab.horizontalOffset());
            tab.scroll(new dev.tuiframe.input.PointerEvent(3, 5, dev.tuiframe.input.PointerEvent.Kind.SCROLL_RIGHT,
                dev.tuiframe.input.PointerEvent.Button.NONE, Set.of()));
            assertTrue(tab.horizontalOffset() > 0);
        }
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
