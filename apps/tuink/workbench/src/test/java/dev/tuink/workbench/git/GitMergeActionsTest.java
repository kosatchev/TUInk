package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryMerge.*;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitMergeActionsTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static final RepositorySnapshot SNAPSHOT = new RepositorySnapshot(LOCATION,
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0), List.of(), false);
    private static final GitPath PATH = new GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    private static State state(Kind kind, String version, List<GitPath> conflicts) {
        return new State(SNAPSHOT, kind, version, "metadata", "index", List.of(), "", "", "", "", conflicts, List.of());
    }
    private static Conflict conflict(State state, String disk) {
        var side = new Side(1, PATH, "100644", "a".repeat(40), "Base", List.of("text"), "");
        return new Conflict(state, PATH, side, side, side, disk, "regular", true);
    }
    private static Plan plan(State state, Action action, String source) {
        return new Plan(state, action, source, "b".repeat(40), List.of(PATH), "working", null, null);
    }
    private static class Service implements RepositoryService {
        State observed = state(Kind.MERGE, "version", List.of());
        String disk = "saved";
        int prepared;
        @Override public Result status(String folder, BooleanSupplier token) { return new Ready(SNAPSHOT); }
        @Override public StateResult mergeState(RepositoryBranches.Request request, BooleanSupplier token) {
            assertEquals(SNAPSHOT.head(), request.head()); return new StateReady(observed);
        }
        @Override public ConflictResult mergeConflict(State state, GitPath path, BooleanSupplier token) { return new ConflictReady(conflict(state, disk)); }
        @Override public PlanResult prepareMergeControl(State state, Action action, BooleanSupplier token) {
            prepared++; return new PlanReady(plan(state, action, ""));
        }
        @Override public PlanResult prepareResolution(Conflict conflict, Choice choice, BooleanSupplier token) {
            prepared++; return new PlanReady(new Plan(conflict.state(), Action.RESOLVE, "", "", List.of(PATH), "working", conflict, choice));
        }
    }
    @Test void continuingAResolvedMergeRequestsTheNormalCommitRatherThanANativeContinue() throws Exception {
        var service = new Service(); var actions = new GitMergeActions(service);
        var result = assertInstanceOf(GitMergeActions.CommitRequired.class, actions.control(LOCATION, Action.CONTINUE, () -> false));
        assertEquals(service.observed, result.state()); assertEquals(0, service.prepared);
        service.observed = state(Kind.REBASE, "version", List.of());
        assertInstanceOf(GitMergeActions.Review.class, actions.control(LOCATION, Action.CONTINUE, () -> false));
        assertEquals(1, service.prepared);
    }
    @Test void unresolvedMergeCannotProceedToCommit() {
        var service = new Service(); service.observed = state(Kind.MERGE, "version", List.of(PATH));
        assertTrue(assertThrows(IOException.class, () -> new GitMergeActions(service).control(LOCATION, Action.CONTINUE, () -> false)).getMessage().contains("every conflict"));
        assertEquals(0, service.prepared);
    }
    @Test void aSavedResolutionRequiresTheExactSavedBytesAndCapturedStages() throws Exception {
        var service = new Service(); var actions = new GitMergeActions(service);
        var selected = conflict(service.observed, "old");
        assertThrows(IOException.class, () -> actions.resolution(selected, Choice.SAVED, null));
        var captured = actions.resolution(selected, Choice.SAVED, "saved");
        service.observed = state(Kind.MERGE, "changed", List.of());
        assertTrue(assertThrows(IOException.class, () -> actions.resolve(captured, () -> false)).getMessage().contains("stages changed"));
        service.observed = selected.state(); service.disk = "external";
        assertTrue(assertThrows(IOException.class, () -> actions.resolve(captured, () -> false)).getMessage().contains("Saved file differs"));
        assertEquals(0, service.prepared);
        service.disk = "saved";
        var prepared = actions.resolve(captured, () -> false);
        assertEquals("saved", prepared.conflict().diskVersion()); assertEquals(Choice.SAVED, prepared.choice()); assertEquals(1, service.prepared);
    }
    @Test void editedSourceMustBeReviewedBeforeConsultingDirtyDocuments() {
        var actions = new GitMergeActions(new Service()); var reviewed = plan(state(Kind.NONE, "version", List.of()), Action.START, "topic");
        assertInstanceOf(GitActionDecision.Prepare.class, actions.apply("other", reviewed, ignored -> { throw new AssertionError(); }));
        assertInstanceOf(GitActionDecision.Confirm.class, actions.apply("topic", reviewed, ignored -> true));
        assertInstanceOf(GitActionDecision.Write.class, actions.apply("topic", reviewed, ignored -> false));
    }
}
