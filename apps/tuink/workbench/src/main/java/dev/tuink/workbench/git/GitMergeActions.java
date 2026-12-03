package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryMerge.*;
import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Complete merge/control/resolution preparation and decisions, independent of review forms. */
public final class GitMergeActions {
    public sealed interface ControlResult extends GitReadCoordinator.OwnedResult permits CommitRequired, Review {}
    public record CommitRequired(State state) implements ControlResult { @Override public void close() {} }
    public record Review(Plan plan) implements ControlResult { @Override public void close() { plan.close(); } }
    public record Resolution(Conflict selected, Choice choice, String expectedVersion) {}
    public sealed interface Resume permits Start, Resolve, Control {}
    public record Start(String source) implements Resume {}
    public record Resolve(Conflict conflict, Choice choice) implements Resume {}
    public record Control(Action action) implements Resume {}
    private final RepositoryService service;
    private final GitPreparation preparation;
    public GitMergeActions(RepositoryService service) {
        this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service);
    }
    public State state(RepositorySnapshot.Location location, BooleanSupplier cancelled) throws IOException {
        var result = service.mergeState(preparation.context(location, cancelled), cancelled);
        if (result instanceof StateReady ready) return ready.state();
        throw failure(result, "Cannot read Git operation");
    }
    public Conflict conflict(RepositorySnapshot.Location location, GitPath path, BooleanSupplier cancelled) throws IOException {
        return conflict(state(location, cancelled), path, cancelled);
    }
    private Conflict conflict(State state, GitPath path, BooleanSupplier cancelled) throws IOException {
        var result = service.mergeConflict(state, path, cancelled);
        if (result instanceof ConflictReady ready) return ready.conflict();
        throw failure(result, "Conflict is unavailable");
    }
    public Plan prepare(RepositorySnapshot.Location location, String source, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareMerge(state(location, cancelled), source, cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw failure(result, "Merge is unavailable");
    }
    public GitActionDecision<Plan> apply(String source, Plan reviewed, Predicate<Plan> dirty) {
        return GitActionDecision.decide(reviewed, reviewed != null && reviewed.sourceRef().equals(source), dirty);
    }
    public ControlResult control(RepositorySnapshot.Location location, Action action, BooleanSupplier cancelled) throws IOException {
        var state = state(location, cancelled);
        if (action == Action.CONTINUE && state.kind() == Kind.MERGE) {
            if (!state.canContinue()) throw new IOException("Resolve and stage every conflict before Commit");
            return new CommitRequired(state);
        }
        var result = service.prepareMergeControl(state, action, cancelled);
        if (result instanceof PlanReady ready) return new Review(ready.plan());
        throw failure(result, "Action is unavailable");
    }
    public Resolution resolution(Conflict selected, Choice choice, String savedFingerprint) throws IOException {
        if (choice == Choice.SAVED && savedFingerprint == null) throw new IOException("Save Result first (Ctrl+S), then Mark resolved");
        return new Resolution(selected, choice, savedFingerprint == null ? selected.diskVersion() : savedFingerprint);
    }
    public Plan resolve(Resolution request, BooleanSupplier cancelled) throws IOException {
        var selected = request.selected();
        var state = state(selected.state().snapshot().location(), cancelled);
        if (!state.version().equals(selected.state().version())) throw new IOException("Conflict stages changed; Refresh conflict before resolving");
        var conflict = conflict(state, selected.path(), cancelled);
        if (!conflict.diskVersion().equals(request.expectedVersion()))
            throw new IOException("Saved file differs from the captured Source; Update from disk or Save, then Refresh conflict");
        var result = service.prepareResolution(conflict, request.choice(), cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw failure(result, "Cannot prepare file decision");
    }
    public Resume resume(Plan plan) {
        if (plan.action() == Action.START) return new Start(plan.sourceRef());
        if (plan.action() == Action.RESOLVE) return new Resolve(plan.conflict(), plan.choice());
        return new Control(plan.action());
    }
    private static IOException failure(Object result, String fallback) {
        return new IOException(result instanceof Failure failure ? failure.message() : fallback);
    }
}
