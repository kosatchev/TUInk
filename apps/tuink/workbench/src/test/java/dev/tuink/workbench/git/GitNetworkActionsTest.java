package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitNetworkActionsTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static final RepositorySnapshot.Head HEAD = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "origin/main", 0, 0);
    private final GitNetworkActions actions = new GitNetworkActions(new RepositoryService() {
        public Result status(String folder, BooleanSupplier token) { throw new AssertionError(); }
    });
    private static Catalog catalog() {
        return new Catalog(new RepositoryBranches.Request(LOCATION, HEAD), List.of(
            new Remote("shared", List.of("shared"), List.of("shared"), false, null, ""),
            new Remote("backup", List.of("backup"), List.of("backup"), true, null, ""),
            new Remote("origin", List.of("https://***@host/repo"), List.of("https://***@host/repo"), true, null, "")), "version", "origin", "refs/heads/server-main");
    }
    private static Selection selection(Action action) { return new Selection(catalog(), action, "origin", "main", "main", false, List.of()); }
    private static Plan plan(Action action) { return new Plan(selection(action), List.of(), List.of(), List.of(), "version", "destination"); }
    @Test void defaultsChooseALocalRemoteAndRespectItsUpstreamAndSelectedRemoteBranch() {
        var defaults = actions.defaults(catalog(), null, Action.PUSH, null, "shared");
        assertEquals(List.of("backup", "origin"), defaults.remotes()); assertEquals("origin", defaults.remote()); assertEquals("server-main", defaults.destination());
        var ref = new RepositoryRefs.Target(LOCATION, HEAD, "refs/remotes/backup/topic", "b".repeat(40), "b".repeat(40));
        defaults = actions.defaults(catalog(), null, Action.PULL_FF, ref, "origin");
        assertEquals("backup", defaults.remote()); assertEquals("topic", defaults.destination());
    }
    @Test void remoteEditingNeverSeedsHiddenCredentialsAsAReplacementUrl() throws Exception {
        var draft = actions.remote(catalog(), ConfigAction.EDIT, "origin");
        assertEquals("", draft.fetchUrl()); assertEquals("", draft.pushUrl()); assertFalse(draft.warning().isEmpty());
        assertThrows(IOException.class, () -> actions.remote(catalog(), ConfigAction.REMOVE, "shared"));
    }
    @Test void resumingWithAMissingRemoteOrSourceRequiresAnotherReview() {
        var defaults = new GitNetworkActions.Defaults(List.of("origin"), "origin", "main", "main", "", List.of("main"), List.of(), false, false);
        assertThrows(IOException.class, () -> actions.resume(defaults, new Selection(catalog(), Action.PUSH, "missing", "main", "main", false, List.of())));
        assertThrows(IOException.class, () -> actions.resume(defaults, new Selection(catalog(), Action.PUSH, "origin", "deleted", "main", false, List.of())));
    }
    @Test void onlyFileChangingActionsConsultDirtyDocumentsAfterMatchingReview() {
        var push = plan(Action.PUSH);
        assertInstanceOf(GitActionDecision.Write.class, actions.apply(push.selection(), push, ignored -> {throw new AssertionError();}));
        var pull = plan(Action.PULL_FF);
        assertInstanceOf(GitActionDecision.Confirm.class, actions.apply(pull.selection(), pull, ignored -> true));
        var changed = new Selection(catalog(), Action.PULL_FF, "backup", "main", "main", false, List.of());
        assertInstanceOf(GitActionDecision.Prepare.class, actions.apply(changed, pull, ignored -> {throw new AssertionError();}));
    }
    @Test void failureRetainsTheLeaseAndSuccessfulCreationAloneMayOpenItsDirectory() {
        var failure = RepositoryWrite.Result.unknown("lost acknowledgement");
        assertTrue(actions.finished(plan(Action.PUSH_LEASE), failure).keepReview());
        assertFalse(actions.finished(plan(Action.PUSH), failure).keepReview());
        var clone = new Creation(CreationKind.CLONE, "file:///new-repo/", "url", "", true);
        assertNull(actions.finished(clone, failure).openDirectory());
        var success = new RepositoryWrite.Result(RepositoryStage.Outcome.APPLIED, null, "receipt", "done", "", false, true, List.of());
        assertEquals(clone.directory(), actions.finished(clone, success).openDirectory());
        assertTrue(actions.finished(clone, success).close());
        assertEquals("Git network request failed", GitNetworkActions.failure(null, new IOException("https://secret@host")));
    }
}
