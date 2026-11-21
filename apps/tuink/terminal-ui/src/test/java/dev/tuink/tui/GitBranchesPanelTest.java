package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GitBranchesPanelTest {
    private static final Rect BOUNDS = new Rect(0, 0, 60, 14);
    private static final FocusContext FOCUS = new FocusContext(true, true, FocusSpace.root(BOUNDS));
    private static Catalog catalog() {
        var request = new Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0));
        var main = new Ref("refs/heads/main", "main", "a".repeat(40), Scope.LOCAL, "main subject", "2026-11-16", "", Tracking.NONE, 0, 0);
        var topic = new Ref("refs/remotes/origin/topic", "origin/topic", "b".repeat(40), Scope.REMOTE, "topic subject", "2026-11-15", "refs/remotes/origin/gone", Tracking.GONE, 0, 0);
        return new Catalog(request, List.of(main, topic), false, 0);
    }
    @Test void typingWhileCatalogLoadsAndCompactResizingPreserveTheFilterAndRawSelection() {
        var panel = new GitBranchesPanel(); panel.context(1); panel.catalogStarted();
        panel.place(BOUNDS, true, true).handle(new TextInput("TOPIC"), FOCUS);
        panel.accept(catalog()); assertTrue(panel.selectionStatus().contains("origin/topic")); assertTrue(panel.selectionStatus().contains("upstream gone"));
        var request = new AtomicReference<ComparisonRequest>(); panel.onCompare(request::set);
        var compact = panel.place(new Rect(0, 0, 10, 3), true, true);
        compact.handle(new TextInput("hidden"), FOCUS); compact.handle(KeyStroke.of(KeyStroke.Key.ENTER), FOCUS);
        assertEquals("TOPIC", panel.filter.text()); assertNull(request.get());
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ENTER), FOCUS);
        panel.place(BOUNDS, true, true).handle(new TextInput("c"), FOCUS);
        assertEquals("refs/remotes/origin/topic", request.get().selected().fullName());
        panel.context(2); assertEquals("", panel.filter.text()); assertTrue(panel.catalogRequested());
    }
    @Test void mouseSortAndDisclosureKeepComparisonAndBackOnTheCapturedBranch() {
        var panel = new GitBranchesPanel(); var catalog = catalog(); panel.context(1); panel.accept(catalog);
        var request = new AtomicReference<ComparisonRequest>(); panel.onCompare(request::set);
        panel.place(BOUNDS, true, true).handle(press(0, 10), FOCUS);
        assertEquals(dev.tuink.project.git.RepositoryHistory.Order.CHRONOLOGICAL, panel.tree.order());
        panel.place(BOUNDS, true, true).handle(new TextInput("topic"), FOCUS);
        panel.place(BOUNDS, true, true).handle(KeyStroke.of(KeyStroke.Key.ENTER), FOCUS);
        int source = panel.tree.selectedIndex();
        panel.place(BOUNDS, true, true).handle(press(source + 2, 2), FOCUS);
        assertEquals("refs/remotes/origin/topic", panel.tree.target().branch().fullName());
        panel.place(BOUNDS, true, true).handle(new TextInput("b"), FOCUS);
        assertEquals(Mode.MERGE_BASE, request.get().mode()); assertEquals(catalog.refs().get(1), request.get().selected());
        var comparison = new Comparison(request.get(), "a".repeat(40), "b".repeat(40), List.of(), false);
        panel.accept(comparison); assertTrue(panel.escape()); assertTrue(panel.selectionStatus().startsWith("origin/topic ·"));
    }
    @Test void retainedPlacementsCannotActivateAReplacedCatalogOrFilter() {
        var panel = new GitBranchesPanel(); panel.context(1); panel.accept(catalog());
        var request = new AtomicReference<ComparisonRequest>(); panel.onCompare(request::set);
        var old = panel.place(BOUNDS, true, true); panel.context(2); panel.accept(catalog());
        old.handle(KeyStroke.of(KeyStroke.Key.ENTER), FOCUS); assertNull(request.get());
        var next = panel.place(BOUNDS, true, true); panel.filter.set("topic"); panel.changed();
        next.handle(KeyStroke.of(KeyStroke.Key.ENTER), FOCUS); assertNull(request.get());
        panel.place(BOUNDS, true, true).handle(new TextInput("c"), FOCUS);
        assertEquals("origin/topic", request.get().selected().name());
    }
    private static PointerEvent press(int row, int column) {
        return new PointerEvent(row, column, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of());
    }
}
