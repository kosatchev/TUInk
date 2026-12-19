package dev.tuink.tui;

import static dev.tuink.tui.GitOperationController.interruptedSeries;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryLocal;
import dev.tuink.project.git.RepositoryMerge;
import dev.tuink.project.git.RepositoryPatchTransfer;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryWrite;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GitOperationControllerTest {
    private static final RepositoryWrite.Result PARTIAL = result(RepositoryStage.Outcome.CHANGED, false);

    @Test void onlyAPartiallyAppliedSeriesOpensConflictDetails() {
        var series = patch(RepositoryPatchTransfer.Action.APPLY_SERIES);
        assertTrue(interruptedSeries(series, PARTIAL));
        assertFalse(interruptedSeries(series, result(RepositoryStage.Outcome.CHANGED, true)));
        assertFalse(interruptedSeries(series, result(RepositoryStage.Outcome.UNCHANGED, false)));
        assertFalse(interruptedSeries(series, RepositoryWrite.Result.unknown("Check result")));
        assertFalse(interruptedSeries(patch(RepositoryPatchTransfer.Action.IMPORT_PATCH), PARTIAL));
    }

    @Test void onlyContinueAndSkipInAnExistingAmSessionReopenConflictDetails() {
        for (var action : List.of(RepositoryMerge.Action.CONTINUE, RepositoryMerge.Action.SKIP)) {
            assertTrue(interruptedSeries(control(RepositoryMerge.Kind.AM, action), PARTIAL));
            assertFalse(interruptedSeries(control(RepositoryMerge.Kind.REBASE, action), PARTIAL));
        }
        assertFalse(interruptedSeries(control(RepositoryMerge.Kind.AM, RepositoryMerge.Action.ABORT), PARTIAL));
    }

    private static RepositoryWrite.Result result(RepositoryStage.Outcome outcome, boolean success) {
        return new RepositoryWrite.Result(outcome, null, "", "", "", false, success, List.of());
    }

    private static RepositoryMerge.State state(RepositoryMerge.Kind kind) {
        var snapshot = GitWorkflowControllerTest.snapshot(GitWorkflowControllerTest.A);
        return new RepositoryMerge.State(snapshot, kind, "", "", "", List.of(), "", "", "", "", List.of(), List.of());
    }

    private static RepositoryMerge.Plan control(RepositoryMerge.Kind kind, RepositoryMerge.Action action) {
        return new RepositoryMerge.Plan(state(kind), action, "", "", List.of(), "", null, null);
    }

    private static RepositoryPatchTransfer.Plan patch(RepositoryPatchTransfer.Action action) {
        var before = state(RepositoryMerge.Kind.NONE);
        var context = new RepositoryBranches.Request(before.snapshot().location(), before.snapshot().head());
        var spec = new RepositoryPatchTransfer.Spec(context, action, "mail.patch",
            RepositoryPatchTransfer.Scope.BOTH, "", "", null);
        var lease = new RepositoryLocal.Lease(before, List.of(), "", Map.of(), "");
        return new RepositoryPatchTransfer.Plan(spec, lease, new byte[0], "", "", "", "", 2, List.of(), List.of());
    }
}
