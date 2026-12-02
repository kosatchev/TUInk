package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Detached review preparation and revalidation after Save; form controls never cross this boundary. */
public final class GitPreparation {
    private final RepositoryService service;
    public GitPreparation(RepositoryService service) { this.service = Objects.requireNonNull(service); }
    public RepositorySubmodules.Plan prepare(RepositorySubmodules.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareSubmodule(spec, cancelled);
        if (result instanceof RepositorySubmodules.Prepared ready) return ready.plan();
        throw toolFailure(result);
    }
    public RepositoryLfs.Plan prepare(RepositoryLfs.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareLfs(spec, cancelled);
        if (result instanceof RepositoryLfs.Prepared ready) return ready.plan();
        throw toolFailure(result);
    }
    public RepositorySigning.Plan prepare(RepositorySigning.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareSigning(spec, cancelled);
        if (result instanceof RepositorySigning.Prepared ready) return ready.plan();
        throw toolFailure(result);
    }
    public RepositoryBisectRun.Plan prepare(RepositoryBisectRun.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareBisectRun(spec, cancelled);
        if (result instanceof RepositoryBisectRun.Prepared ready) return ready.plan();
        throw toolFailure(result);
    }
    public RepositoryWorktrees.Plan prepare(RepositoryWorktrees.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareWorktree(spec, cancelled);
        if (result instanceof RepositoryWorktrees.PlanReady ready) return ready.plan();
        throw new IOException(result instanceof RepositoryWorktrees.Failure failure ? failure.message() : "Worktree unavailable");
    }
    public RepositoryPatchTransfer.Plan prepare(RepositoryPatchTransfer.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.preparePatchTransfer(spec, cancelled);
        if (result instanceof RepositoryPatchTransfer.PlanReady ready) return ready.plan();
        throw new IOException(result instanceof RepositoryPatchTransfer.Failure failure ? failure.message() : "Patch unavailable");
    }
    public RepositoryBisect.Plan prepare(RepositoryBisect.Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareBisect(spec, cancelled);
        if (result instanceof RepositoryBisect.PlanReady ready) return ready.plan();
        throw new IOException(result instanceof RepositoryBisect.Failure failure ? failure.message() : "Bisect unavailable");
    }
    public sealed interface CommitResult permits CommitReady, CommitFailed {}
    public record CommitReady(RepositoryCommit.Preview preview, RepositoryInspect.Details details, String problem) implements CommitResult {}
    public record CommitFailed(String message) implements CommitResult {}
    public CommitResult commit(RepositorySnapshot.Location location, RepositoryCommit.Mode mode,
        RepositoryRefs.Target selected, BooleanSupplier cancelled) {
        var result = service.prepareCommit(location.workTree(), cancelled);
        if (!(result instanceof RepositoryCommit.Ready ready))
            return new CommitFailed(result instanceof RepositoryCommit.Failure failure ? failure.message() : "");
        if (mode == RepositoryCommit.Mode.NORMAL) return new CommitReady(ready.preview(), null, "");
        var snapshot = ready.preview().snapshot();
        var target = mode == RepositoryCommit.Mode.FIXUP ? selected : snapshot.head().objectId().isEmpty() ? null
            : new RepositoryRefs.Target(snapshot.location(), snapshot.head(), "", snapshot.head().objectId(), snapshot.head().objectId());
        if (target == null) return new CommitReady(ready.preview(), null, "No commit selected");
        var details = service.details(target, cancelled);
        return new CommitReady(ready.preview(), details instanceof RepositoryInspect.DetailsReady data ? data.details() : null,
            details instanceof RepositoryInspect.Failure failure ? failure.message() : "");
    }
    public RepositoryBranches.Request context(RepositorySnapshot.Location location, BooleanSupplier token) throws IOException {
        var observed = service.status(location.workTree(), token);
        if (observed instanceof RepositoryService.Ready ready && ready.snapshot().location().equals(location))
            return new RepositoryBranches.Request(location, ready.snapshot().head());
        throw new IOException("Repository context changed");
    }
    private RepositoryMerge.State mergeState(RepositorySnapshot.Location location, BooleanSupplier token) throws IOException {
        var result = service.mergeState(context(location, token), token);
        if (result instanceof RepositoryMerge.StateReady ready) return ready.state();
        throw new IOException(result instanceof RepositoryMerge.Failure failure ? failure.message() : "Cannot read the native operation");
    }
    private RepositoryStash.Catalog stashes(RepositorySnapshot.Location location, BooleanSupplier token) throws IOException {
        var result = service.stashes(context(location, token), token);
        if (result instanceof RepositoryStash.CatalogReady ready) return ready.catalog();
        throw new IOException(result instanceof RepositoryStash.Failure failure ? failure.message() : "Cannot read Stash");
    }
    private RepositoryStash.Plan prepareStash(RepositoryStash.Selection selection, BooleanSupplier token) throws IOException {
        var result = service.prepareStash(selection, token);
        if (result instanceof RepositoryStash.PlanReady ready) return ready.plan();
        throw new IOException(result instanceof RepositoryStash.Failure failure ? failure.message() : "Cannot prepare Stash action");
    }
    private RepositoryRecovery.Plan prepareReset(RepositoryRecovery.Spec spec, BooleanSupplier token) throws IOException {
        var result = service.prepareReset(spec, token);
        if (result instanceof RepositoryRecovery.PlanReady ready) return ready.plan();
        throw new IOException(result instanceof RepositoryRecovery.Failure failure ? failure.message() : "Reset is unavailable");
    }
    private RepositorySubmodules.Catalog modules(RepositoryBranches.Request context, BooleanSupplier token) throws IOException {
        var result = service.submodules(context, token);
        if (result instanceof RepositorySubmodules.Ready ready) return ready.catalog();
        throw toolFailure(result);
    }
    private RepositoryLfs.Catalog lfs(RepositoryBranches.Request context, BooleanSupplier token) throws IOException {
        var result = service.lfs(context, token);
        if (result instanceof RepositoryLfs.Ready ready) return ready.catalog();
        throw toolFailure(result);
    }
    private static IOException rewriteFailure(Object result) {
        return new IOException(result instanceof RepositoryRewrite.Failure failure ? failure.message() : "Replay inputs are unavailable");
    }
    private static IOException toolFailure(Object result) {
        return new IOException(result instanceof RepositorySubmodules.Failure f ? f.message()
            : result instanceof RepositoryLfs.Failure f ? f.message() : result instanceof RepositorySigning.Failure f ? f.message()
            : result instanceof RepositoryBisectRun.Failure f ? f.message() : "Git tool is unavailable");
    }
    public RepositoryLocal.Request resumeAdvanced(RepositoryLocal.Request old, BooleanSupplier token) throws IOException {
        var plan = prepareAdvanced(old, token);
        if (!old.lease().refs().equals(plan.lease().refs()) || !old.lease().configVersion().equals(plan.lease().configVersion())
            || !old.lease().before().indexManifest().equals(plan.lease().before().indexManifest())) {
            plan.close(); throw new IOException("Git refs, config or index changed while saving; Review again");
        }
        return plan;
    }
    public RepositoryStash.Plan resumeStash(RepositoryStash.Plan plan, BooleanSupplier token) throws IOException {
        var captured = plan.selection();
        var catalog = stashes(plan.location(), token);
        if (!catalog.version().equals(captured.catalog().version()))
            throw new IOException("Stash list changed while saving; select the entry again");
        // A newly saved copy must never be swept into the reviewed Include untracked scope.
        var selection = new RepositoryStash.Selection(catalog, captured.entry(), captured.action(), captured.message(),
            captured.action() == RepositoryStash.Action.CREATE ? plan.paths() : captured.paths(),
            captured.includeUntracked(), captured.keepIndex(), captured.restoreIndex(), captured.branch());
        return prepareStash(selection, token);
    }

    public RepositoryRewrite.Plan resumeRewrite(RepositoryRewrite.Plan previous, BooleanSupplier token) throws IOException {
        RepositoryRewrite.PlanResult result;
        if (previous.control() != null) {
            var now = mergeState(previous.location(), token);
            var before = previous.draft().before();
            if (now.kind() != before.kind() || !now.originalHead().equals(before.originalHead())
                || !now.originalRef().equals(before.originalRef()) || !now.incoming().equals(before.incoming()))
                throw new IOException("The native operation changed while saving; Review again");
            result = service.prepareRewriteControl(now, previous.control(), previous.message(), token);
        } else {
            var context = context(previous.location(), token);
            if (!context.head().equals(previous.head())) throw new IOException("HEAD changed while saving; build a new plan");
            var spec = previous.draft().spec();
            var fresh = service.rewriteDraft(new RepositoryRewrite.Spec(context, spec.mode(), spec.source(), spec.upstream(),
                spec.onto(), spec.mainline(), spec.flatten()), token);
            if (!(fresh instanceof RepositoryRewrite.DraftReady ready)) throw rewriteFailure(fresh);
            var draft = ready.draft();
            if (!draft.sourceId().equals(previous.draft().sourceId()) || !draft.upstreamId().equals(previous.draft().upstreamId())
                || !draft.ontoId().equals(previous.draft().ontoId()))
                throw new IOException("A replay target changed while saving; build a new plan");
            result = service.prepareRewrite(draft, previous.steps(), token);
        }
        if (result instanceof RepositoryRewrite.PlanReady ready) return ready.plan();
        throw rewriteFailure(result);
    }

    public RepositoryRecovery.Plan resumeReset(RepositoryRecovery.Plan plan, BooleanSupplier token) throws IOException {
        var context = context(plan.location(), token);
        if (context.head().kind() != plan.head().kind() || !context.head().name().equals(plan.head().name())
            || !context.head().objectId().equals(plan.head().objectId()))
            throw new IOException("HEAD changed while saving; Review Reset again");
        var next = prepareReset(new RepositoryRecovery.Spec(context, plan.spec().mode(), plan.spec().source()), token);
        if (!next.targetId().equals(plan.targetId())) throw new IOException("Reset target moved while saving; Review again");
        return next;
    }

    public RepositoryLocal.Request resumeLocal(RepositoryLocal.Request previous, BooleanSupplier token) throws IOException {
        var context = context(previous.location(), token);
        if (!context.head().equals(previous.head())) throw new IOException("HEAD changed while saving; Review the action again");
        if (previous instanceof RepositoryPatchTransfer.Plan old) {
            var spec = old.spec();
            var next = prepare(new RepositoryPatchTransfer.Spec(context, spec.action(), spec.file(), spec.scope(),
                spec.before(), spec.after(), spec.path()), token);
            if (!Arrays.equals(old.payload(), next.payload()) || !old.beforeId().equals(next.beforeId()) || !old.afterId().equals(next.afterId())) {
                next.close(); throw new IOException("Patch changed while saving; Review again");
            }
            return next;
        }
        if (previous instanceof RepositoryBisect.Plan old) {
            var spec = old.spec();
            var next = prepare(new RepositoryBisect.Spec(context, spec.action(), spec.good(), spec.bad()), token);
            if (!old.goodId().equals(next.goodId()) || !old.badId().equals(next.badId()) || !old.state().version().equals(next.state().version())) {
                next.close(); throw new IOException("Bisect changed while saving; Review again");
            }
            return next;
        }
        throw new IOException("Reopen the worktree action after saving");
    }

    private RepositoryLocal.Request prepareAdvanced(RepositoryLocal.Request old, BooleanSupplier token) throws IOException {
        var context = context(old.location(), token);
        if (!context.head().equals(old.head())) throw new IOException("HEAD changed while saving; Review again");
        if (old instanceof RepositorySubmodules.Plan previous) {
            var catalog = modules(context, token);
            var entry = catalog.entries().stream().filter(candidate -> candidate.path().equals(previous.spec().entry().path())
                && candidate.targetId().equals(previous.spec().entry().targetId())).findFirst().orElseThrow();
            return prepare(new RepositorySubmodules.Spec(catalog, entry, previous.spec().action()), token);
        }
        if (old instanceof RepositoryLfs.Plan previous)
            return prepare(new RepositoryLfs.Spec(lfs(context, token), previous.spec().action(), previous.spec().value()), token);
        if (old instanceof RepositoryBisectRun.Plan previous)
            return prepare(new RepositoryBisectRun.Spec(context, previous.spec().command(), previous.spec().directory(),
                previous.spec().testTimeoutSeconds(), previous.spec().maximumSteps()), token);
        throw new IOException("Reopen Signing after saving");
    }
}
