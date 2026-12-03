package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitReplayRecoveryTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static final RepositorySnapshot SNAPSHOT = new RepositorySnapshot(LOCATION,
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), List.of(), false);
    private static RepositoryMerge.State state(String version) {
        return new RepositoryMerge.State(SNAPSHOT, RepositoryMerge.Kind.REBASE, version, "metadata", "index", List.of(), "", "", "", "", List.of(), List.of());
    }
    private static class Service implements RepositoryService {
        RepositoryMerge.State observed = state("current"); int prepares;
        List<RepositoryRecovery.Entry> entries = List.of();
        public Result status(String folder, BooleanSupplier cancelled) { return new Ready(SNAPSHOT); }
        public RepositoryMerge.StateResult mergeState(RepositoryBranches.Request context, BooleanSupplier cancelled) { return new RepositoryMerge.StateReady(observed); }
        public RepositoryRewrite.PlanResult prepareRewriteControl(RepositoryMerge.State before, RepositoryMerge.Action action, String message, BooleanSupplier cancelled) {
            prepares++;
            var spec = new RepositoryRewrite.Spec(new RepositoryBranches.Request(LOCATION, SNAPSHOT.head()), RepositoryRewrite.Mode.REBASE, "topic", "", "", 0, false);
            var draft = new RepositoryRewrite.Draft(spec, before, "b".repeat(40), "a".repeat(40), "a".repeat(40), List.of(), List.of(), "history");
            return new RepositoryRewrite.PlanReady(new RepositoryRewrite.Plan(draft, List.of(), List.of(), "working", action, message, "editor"));
        }
        public RepositoryRecovery.CatalogResult reflog(RepositoryBranches.Request context, String ref, int limit, BooleanSupplier cancelled) {
            return new RepositoryRecovery.CatalogReady(new RepositoryRecovery.Catalog(SNAPSHOT, ref, entries, "fresh", false, limit));
        }
    }
    @Test void controlsRejectAChangedDisplayedOperationBeforePreparingAWrite() throws Exception {
        var service = new Service(); var actions = new GitRewriteActions(service);
        assertThrows(IOException.class, () -> actions.control(LOCATION, "previous", RepositoryMerge.Action.ABORT, () -> false));
        assertEquals(0, service.prepares);
        assertEquals(RepositoryMerge.Action.ABORT, actions.control(LOCATION, "current", RepositoryMerge.Action.ABORT, () -> false).control());
        assertEquals(1, service.prepares);
    }
    @Test void changedContinuationTextRequiresAnotherReviewAndIsCapturedBeforeWorkerExecution() throws Exception {
        var service = new Service(); var actions = new GitRewriteActions(service);
        var reviewed = actions.control(LOCATION, "current", RepositoryMerge.Action.CONTINUE, () -> false);
        var captured = new GitRewriteActions.Input(null, null, List.of(), RepositoryMerge.Action.CONTINUE, service.observed, "edited message");
        assertInstanceOf(GitRewriteActions.Prepare.class, actions.apply(captured, reviewed, ignored -> {throw new AssertionError();}));
        var next = actions.prepare(captured, () -> false);
        assertEquals("edited message", next.message());
        assertInstanceOf(GitRewriteActions.Confirm.class, actions.apply(captured, next, ignored -> true));
        assertInstanceOf(GitRewriteActions.Write.class, actions.apply(captured, next, ignored -> false));
    }
    @Test void replayNeedsAFreshDraftWhenTheSourceSpecChanges() {
        var actions = new GitRewriteActions(new Service());
        var spec = new RepositoryRewrite.Spec(new RepositoryBranches.Request(LOCATION, SNAPSHOT.head()), RepositoryRewrite.Mode.REBASE, "new-topic", "", "", 0, false);
        var input = new GitRewriteActions.Input(spec, null, List.of(), null, null, "");
        assertInstanceOf(GitRewriteActions.LoadDraft.class, actions.apply(input, null, ignored -> {throw new AssertionError();}));
    }
    @Test void olderReflogPagesCannotSilentlyReplaceTheAlreadyDisplayedEntries() throws Exception {
        var service = new Service(); var actions = new GitRecoveryActions(service);
        var entry = new RepositoryRecovery.Entry("a".repeat(40), "HEAD@{0}", 1, "one", "author", "email");
        var previous = new RepositoryRecovery.Catalog(SNAPSHOT, "HEAD", List.of(entry), "old", true, 200);
        service.entries = List.of(new RepositoryRecovery.Entry("b".repeat(40), "HEAD@{0}", 2, "two", "author", "email"));
        assertThrows(IOException.class, () -> actions.page(previous, true, () -> false));
        assertEquals(service.entries, actions.page(previous, false, () -> false).entries());
        service.entries = List.of(entry, new RepositoryRecovery.Entry("b".repeat(40), "HEAD@{1}", 0, "older", "author", "email"));
        var older = actions.page(previous, true, () -> false); assertEquals(400, older.limit()); assertEquals(entry, older.entries().get(0));
    }
}
