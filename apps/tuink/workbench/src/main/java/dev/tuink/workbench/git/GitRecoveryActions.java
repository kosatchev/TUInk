package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRecovery.*;
import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Reflog paging preserves its captured prefix; reset review is tied to the exact requested intent. */
public final class GitRecoveryActions {
    private final RepositoryService service;
    private final GitPreparation preparation;
    public GitRecoveryActions(RepositoryService service) { this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service); }
    public Catalog catalog(RepositorySnapshot.Location location, String ref, int limit, BooleanSupplier cancelled) throws IOException {
        var result = service.reflog(preparation.context(location, cancelled), ref, limit, cancelled);
        if (result instanceof CatalogReady ready) return ready.catalog();
        throw new IOException(result instanceof Failure failure ? failure.message() : "Reflog is unavailable");
    }
    public Catalog page(Catalog previous, boolean older, BooleanSupplier cancelled) throws IOException {
        if (older && (!previous.truncated() || previous.limit() >= 5000)) return previous;
        int limit = older ? Math.min(5000, previous.limit() + 200) : previous.limit();
        var next = catalog(previous.snapshot().location(), previous.ref(), limit, cancelled);
        if (older && (next.entries().size() < previous.entries().size() || !next.entries().subList(0, previous.entries().size()).equals(previous.entries())))
            throw new IOException("Reflog changed; Refresh before loading older entries");
        return next;
    }
    public Plan prepare(Spec spec, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareReset(spec, cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw new IOException(result instanceof Failure failure ? failure.message() : "Reset is unavailable");
    }
    public GitActionDecision<Plan> apply(Spec spec, Plan reviewed, Predicate<Plan> dirty) {
        return GitActionDecision.decide(reviewed, reviewed != null && reviewed.spec().equals(spec), dirty);
    }
}
