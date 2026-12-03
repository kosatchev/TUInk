package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitStashActionsTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static Catalog catalog(List<Entry> entries, String version) {
        return new Catalog(new RepositorySnapshot(LOCATION, new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), List.of(), false), entries, version, false);
    }
    private final GitStashActions actions = new GitStashActions(new RepositoryService() {
        public Result status(String folder, BooleanSupplier token) { throw new AssertionError(); }
    });
    @Test void aShiftedSelectorFollowsOnlyOnePinnedObjectAndRejectsAmbiguity() throws Exception {
        var previous = new Entry("stash@{0}", "a".repeat(40), 1, "saved", "main");
        var shifted = new Entry("stash@{1}", previous.objectId(), 1, "saved", "main");
        assertEquals(shifted, actions.selected(catalog(List.of(shifted), "new"), previous));
        var duplicate = new Entry("stash@{2}", previous.objectId(), 2, "duplicate", "main");
        assertThrows(IOException.class, () -> actions.selected(catalog(List.of(shifted, duplicate), "new"), previous));
        assertThrows(IOException.class, () -> actions.selected(catalog(List.of(), "new"), previous));
    }
    @Test void selectedFileAndAllSavedAreDistinctScopesAndDirtyBuffersAreOnlyCandidates() {
        var file = new GitPath("selected.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)); var other = new GitPath("dirty.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)); var catalog = catalog(List.of(), "old");
        var all = actions.selection(new GitStashActions.Draft(catalog, null, Action.CREATE, GitStashActions.Scope.ALL_SAVED,
            file, "message", true, false, false, ""), List.of(file, other, file));
        assertEquals(List.of(file, other), all.paths()); assertTrue(all.allSaved());
        var selected = actions.selection(new GitStashActions.Draft(catalog, null, Action.CREATE, GitStashActions.Scope.SELECTED_FILE,
            file, "message", true, false, false, ""), List.of(other));
        assertEquals(List.of(file), selected.paths()); assertFalse(selected.allSaved());
    }
    @Test void providerRefreshedObservationRetainsReviewButAnEditedIntentDoesNot() {
        var old = catalog(List.of(), "old"); var fresh = catalog(List.of(), "fresh");
        var selected = new Selection(old, null, Action.CREATE, "message", List.of(new GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8))), false, false, false, "", true);
        var refreshed = new Selection(fresh, null, selected.action(), selected.message(), selected.paths(), false, false, false, "", true);
        var plan = new Plan(refreshed, "base", selected.paths(), selected.paths(), "index", "flags", "working", "operation", "outside");
        assertInstanceOf(GitActionDecision.Write.class, actions.apply(selected, plan, ignored -> false));
        assertInstanceOf(GitActionDecision.Confirm.class, actions.apply(selected, plan, ignored -> true));
        var edited = new Selection(old, null, Action.CREATE, "changed", selected.paths(), false, false, false, "", true);
        assertInstanceOf(GitActionDecision.Prepare.class, actions.apply(edited, plan, ignored -> { throw new AssertionError(); }));
    }
}
