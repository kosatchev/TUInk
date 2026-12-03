package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Pinned stash selection, reviewed saved-path scope and preparation shared by all frontends. */
public final class GitStashActions {
    public enum Scope { ALL_SAVED, SELECTED_FILE }
    public record Draft(Catalog catalog, Entry entry, Action action, Scope scope, GitPath selectedFile,
        String message, boolean includeUntracked, boolean keepIndex, boolean restoreIndex, String branch) {}
    private final RepositoryService service;
    private final GitPreparation preparation;
    public GitStashActions(RepositoryService service) {
        this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service);
    }
    public Catalog catalog(RepositorySnapshot.Location location, BooleanSupplier cancelled) throws IOException {
        var result = service.stashes(preparation.context(location, cancelled), cancelled);
        if (result instanceof CatalogReady ready) return ready.catalog();
        throw failure(result, "Cannot read Stash");
    }
    public View view(Catalog catalog, Entry entry, BooleanSupplier cancelled) throws IOException {
        var result = service.stashView(catalog, entry, cancelled);
        if (result instanceof ViewReady ready) return ready.view();
        throw failure(result, "Stash is unavailable");
    }
    public Entry selected(Catalog catalog, Entry previous) throws IOException {
        if (previous == null) return null;
        var exact = catalog.selected(previous.selector());
        if (previous.equals(exact)) return exact;
        var matches = catalog.entries().stream().filter(entry -> entry.objectId().equals(previous.objectId())).toList();
        if (matches.size() != 1) throw new IOException("Selected stash moved, disappeared or is ambiguous; select it again");
        return matches.get(0);
    }
    public Selection selection(Draft draft, List<GitPath> dirtyPaths) {
        var paths = new LinkedHashSet<GitPath>();
        if (draft.action() == Action.CREATE) {
            if (draft.scope() == Scope.SELECTED_FILE) { if (draft.selectedFile() != null) paths.add(draft.selectedFile()); }
            else {
                for (var entry : draft.catalog().snapshot().entries()) {
                    paths.add(entry.path()); if (entry.originalPath() != null) paths.add(entry.originalPath());
                }
                paths.addAll(dirtyPaths);
            }
        }
        return new Selection(draft.catalog(), draft.entry(), draft.action(), draft.message(), List.copyOf(paths),
            draft.includeUntracked(), draft.keepIndex(), draft.restoreIndex(), draft.branch(),
            draft.action() == Action.CREATE && draft.scope() == Scope.ALL_SAVED);
    }
    public Plan prepare(Selection selection, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareStash(selection, cancelled);
        if (result instanceof PlanReady ready) return ready.plan();
        throw failure(result, "Cannot prepare Stash action");
    }
    public GitActionDecision<Plan> apply(Selection selection, Plan reviewed, Predicate<Plan> dirty) {
        return GitActionDecision.decide(reviewed, reviewed != null && sameIntent(reviewed.selection(), selection), dirty);
    }
    private static boolean sameIntent(Selection reviewed, Selection current) {
        return reviewed.catalog().snapshot().location().equals(current.catalog().snapshot().location())
            && Objects.equals(reviewed.entry(), current.entry()) && reviewed.action() == current.action()
            && reviewed.message().equals(current.message()) && reviewed.paths().equals(current.paths())
            && reviewed.includeUntracked() == current.includeUntracked() && reviewed.keepIndex() == current.keepIndex()
            && reviewed.restoreIndex() == current.restoreIndex() && reviewed.branch().equals(current.branch())
            && reviewed.allSaved() == current.allSaved();
    }
    private static IOException failure(Object result, String fallback) {
        return new IOException(result instanceof Failure failure ? failure.message() : fallback);
    }
}
