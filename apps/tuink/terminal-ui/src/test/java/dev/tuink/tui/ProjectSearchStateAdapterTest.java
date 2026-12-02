package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.widget.ListView;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.search.ProjectSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectSearchStateAdapterTest {
    @TempDir Path root;

    @Test void statusAndIncrementalBatchesPreserveDisclosureSelectionAndEditableInputs() {
        var panel = new ProjectSearchPanel(); panel.query.set("needle"); panel.includes.set("*.md"); panel.scope = root;
        panel.requestedFocus = ProjectSearchPanel.Target.RESULTS;
        var adapter = new ProjectSearchStateAdapter(panel);
        var first = batch("a", 0); var second = batch("b", 0);
        adapter.adopt(observation(1, 0, List.of(first, second), Set.of(), true, 1));
        panel.listState = new ListView.State(0, 0); panel.toggleSelected(false);
        panel.listState = new ListView.State(2, 1);
        var selected = panel.selectedMatch();
        assertNotNull(selected); assertEquals("b", selected.target().key());
        var rows = panel.rows; var listState = panel.listState;

        adapter.adopt(observation(1, 0, List.of(first, second), Set.of(), true, 2));
        assertSame(rows, panel.rows, "Progress-only observations must not rebuild result rows");
        assertSame(listState, panel.listState);
        assertSame(selected, panel.selectedMatch());
        assertEquals(Set.of("a"), panel.collapsed);
        assertEquals(2, panel.scanned);

        adapter.adopt(observation(1, 0, List.of(first, second, batch("a", 1)), Set.of("a"), false, 3));
        assertSame(selected, panel.selectedMatch(), "Appending another group's batch preserves the selected range");
        assertEquals(Set.of("a"), panel.collapsed);
        assertEquals(2, panel.groups.get("a").matches.size());
        assertEquals(1, panel.groups.get("b").matches.size());
        assertTrue(panel.groups.get("a").stale);
        assertFalse(panel.groups.get("b").stale);
        assertTrue(panel.stale);
        assertEquals("needle", panel.query.text());
        assertEquals("*.md", panel.includes.text());
        assertEquals(root, panel.scope);
        assertEquals(ProjectSearchPanel.Target.RESULTS, panel.requestedFocus);
    }

    @Test void newResultEpochClearsResultsWhileProjectLifetimeAloneClearsDirectoryScope() {
        var panel = new ProjectSearchPanel(); panel.query.set("needle"); panel.includes.set("*.md"); panel.scope = root;
        var adapter = new ProjectSearchStateAdapter(panel);
        adapter.adopt(observation(1, 0, List.of(batch("a", 0)), Set.of(), true, 1));
        panel.toggleSelected(false);
        adapter.adopt(observation(2, 0, List.of(), Set.of(), true, 0));
        assertTrue(panel.rows.isEmpty()); assertTrue(panel.groups.isEmpty()); assertTrue(panel.collapsed.isEmpty());
        assertEquals(root, panel.scope, "A fresh query still uses the chosen directory scope");
        adapter.adopt(observation(3, 1, List.of(), Set.of(), false, 0));
        assertNull(panel.scope, "A directory scope cannot cross a project lifetime");
        assertEquals("needle", panel.query.text()); assertEquals("*.md", panel.includes.text());
    }

    @Test void labelCaptureIsDetachedButControlAccessRemainsOnOwner() throws Exception {
        var panel = new ProjectSearchPanel(); panel.scope = root;
        var adapter = new ProjectSearchStateAdapter(panel);
        var labels = adapter.labels(root);
        panel.scope = root.resolve("replacement");
        var label = new AtomicReference<String>();
        var denied = new AtomicReference<Throwable>();
        Thread worker = new Thread(() -> {
            label.set(labels.apply(root.resolve("note.md")));
            try { adapter.input(); } catch (Throwable failure) { denied.set(failure); }
        });
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
        assertEquals("note.md", label.get());
        assertInstanceOf(IllegalStateException.class, denied.get());
    }

    private static ProjectSearch.Matches batch(String key, int line) {
        var target = new ProjectSearch.Target(key, key + ".md", null, null, 1,
            new ProjectSearch.ReadVersion(null, DocumentOpenMode.UTF_8));
        return new ProjectSearch.Matches(List.of(new ProjectSearch.Match(target, line, 0, 6, "needle", 0)));
    }

    private static ProjectSearchController.Observation observation(long epoch, long scopeReset, List<ProjectSearch.Matches> batches,
                                                                  Set<String> staleGroups, boolean running, long scanned) {
        return new ProjectSearchController.Observation(epoch, scopeReset, 7, running, false, false, !staleGroups.isEmpty(), scanned, 0,
            null, null, batches, List.of(), staleGroups);
    }
}
