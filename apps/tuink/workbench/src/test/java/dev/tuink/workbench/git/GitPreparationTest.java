package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitPreparationTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static RepositorySnapshot snapshot(String head) {
        return new RepositorySnapshot(LOCATION, new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", head.repeat(40), "", 0, 0), List.of(), false);
    }
    private static RepositoryRecovery.Plan reset(RepositorySnapshot snapshot, String target) {
        var state = new RepositoryMerge.State(snapshot, RepositoryMerge.Kind.NONE, "version", "metadata", "index", List.of(), "", "", "", "", List.of(), List.of());
        return new RepositoryRecovery.Plan(new RepositoryRecovery.Spec(new RepositoryBranches.Request(LOCATION, snapshot.head()), RepositoryRecovery.Mode.HARD, "target"),
            state, target.repeat(40), "tree", List.of(), "working");
    }
    @Test void resetCannotFollowAMovingTargetAfterSavingDocuments() {
        var before = snapshot("a"); var reviewed = reset(before, "b");
        var preparation = new GitPreparation(new RepositoryService() {
            public Result status(String folder, BooleanSupplier cancelled) { return new Ready(before); }
            public RepositoryRecovery.PlanResult prepareReset(RepositoryRecovery.Spec spec, BooleanSupplier cancelled) {
                return new RepositoryRecovery.PlanReady(reset(before, "c"));
            }
        });
        assertTrue(assertThrows(IOException.class, () -> preparation.resumeReset(reviewed, () -> false)).getMessage().contains("target moved"));
    }
    @Test void changedHeadBlocksResetBeforePreparingAnotherPlan() {
        var preparation = new GitPreparation(new RepositoryService() {
            public Result status(String folder, BooleanSupplier cancelled) { return new Ready(snapshot("d")); }
            public RepositoryRecovery.PlanResult prepareReset(RepositoryRecovery.Spec spec, BooleanSupplier cancelled) {
                throw new AssertionError("A changed HEAD cannot authorize another reset");
            }
        });
        assertTrue(assertThrows(IOException.class, () -> preparation.resumeReset(reset(snapshot("a"), "b"), () -> false)).getMessage().contains("HEAD changed"));
    }
    @Test void amendUsesTheHeadFromTheReadRatherThanAStaleFormSelection() {
        var actual = snapshot("b"); var requested = new AtomicReference<RepositoryRefs.Target>();
        var preparation = new GitPreparation(new RepositoryService() {
            public Result status(String folder, BooleanSupplier cancelled) { throw new AssertionError(); }
            public RepositoryCommit.Result prepareCommit(String folder, BooleanSupplier cancelled) {
                return new RepositoryCommit.Ready(new RepositoryCommit.Preview(actual, "index", "version", "author", ""));
            }
            public RepositoryInspect.DetailsResult details(RepositoryRefs.Target target, BooleanSupplier cancelled) {
                requested.set(target); return new RepositoryInspect.Failure(Problem.COMMAND_FAILED, "Details unavailable");
            }
        });
        var stale = new RepositoryRefs.Target(LOCATION, snapshot("a").head(), "", "a".repeat(40), "a".repeat(40));
        var result = assertInstanceOf(GitPreparation.CommitReady.class,
            preparation.commit(LOCATION, RepositoryCommit.Mode.AMEND_MESSAGE, stale, () -> false));
        assertEquals(actual.head(), requested.get().head()); assertEquals(actual.head().objectId(), requested.get().commitId());
        assertEquals("Details unavailable", result.problem());
    }
}
