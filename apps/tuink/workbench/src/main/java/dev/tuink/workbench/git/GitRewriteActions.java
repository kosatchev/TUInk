package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Replay preparation, control-version admission and review transitions, without mutable form state. */
public final class GitRewriteActions {
    public record Input(Spec spec, Draft draft, List<Step> steps, RepositoryMerge.Action control,
        RepositoryMerge.State before, String message) {
        public Input { steps = List.copyOf(steps); }
    }
    public sealed interface Decision permits LoadDraft, Prepare, Confirm, Write {}
    public record LoadDraft() implements Decision {}
    public record Prepare() implements Decision {}
    public record Confirm(Plan plan) implements Decision {}
    public record Write(Plan plan) implements Decision {}
    private final RepositoryService service;
    private final GitPreparation preparation;
    private final GitMergeActions merge;
    public GitRewriteActions(RepositoryService service) {
        this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service); merge = new GitMergeActions(service);
    }
    public Draft draft(RepositorySnapshot.Location location, Spec captured, BooleanSupplier cancelled) throws IOException {
        var spec = new Spec(preparation.context(location, cancelled), captured.mode(), captured.source(), captured.upstream(), captured.onto(), captured.mainline(), captured.flatten());
        var result = service.rewriteDraft(spec, cancelled);
        if (result instanceof DraftReady ready) return ready.draft();
        throw failure(result);
    }
    public Continuation continuation(RepositorySnapshot.Location location, BooleanSupplier cancelled) throws IOException {
        var result = service.rewriteContinuation(merge.state(location, cancelled), cancelled);
        if (result instanceof ContinuationReady ready) return ready.continuation();
        throw failure(result);
    }
    public boolean needsContinuation(RepositoryMerge.Action action) { return action == RepositoryMerge.Action.CONTINUE; }
    public Plan control(RepositorySnapshot.Location location, String displayedVersion, RepositoryMerge.Action action, BooleanSupplier cancelled) throws IOException {
        var before = merge.state(location, cancelled);
        if (displayedVersion != null && !displayedVersion.equals(before.version()))
            throw new IOException("The displayed operation changed; Refresh before choosing a control");
        return prepareControl(before, action, "", cancelled);
    }
    public Decision apply(Input input, Plan reviewed, Predicate<Plan> dirty) {
        boolean matches = reviewed != null && (input.control() == null
            ? input.spec().equals(reviewed.draft().spec()) && input.steps().equals(reviewed.steps())
            : input.control() == reviewed.control() && input.message().equals(reviewed.message()));
        if (matches) return dirty.test(reviewed) ? new Confirm(reviewed) : new Write(reviewed);
        if (input.control() == null && (input.draft() == null || !input.spec().equals(input.draft().spec()))) return new LoadDraft();
        return new Prepare();
    }
    public Plan prepare(Input input, BooleanSupplier cancelled) throws IOException {
        if (input.control() != null) return prepareControl(input.before(), input.control(), input.message(), cancelled);
        var result = service.prepareRewrite(input.draft(), input.steps(), cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw failure(result);
    }
    private Plan prepareControl(RepositoryMerge.State before, RepositoryMerge.Action action, String message, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareRewriteControl(before, action, message, cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw failure(result);
    }
    private static IOException failure(Object result) { return new IOException(result instanceof Failure failed ? failed.message() : "Replay inputs are unavailable"); }
}
