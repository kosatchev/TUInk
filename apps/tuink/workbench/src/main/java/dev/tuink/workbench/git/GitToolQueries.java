package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Fresh-context queries and selection admission for local and extended repository tools. */
public final class GitToolQueries {
    public record Inputs(RepositoryBranches.Request context, RepositorySubmodules.Catalog modules,
        RepositoryLfs.Catalog lfs, RepositorySigning.Settings signing, RepositoryBisect.State bisect) {}
    public record Worktrees(RepositoryBranches.Request context, RepositoryWorktrees.Catalog catalog) {}
    private final RepositoryService service;
    private final GitPreparation preparation;
    public GitToolQueries(RepositoryService service) { this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service); }
    public RepositorySubmodules.Catalog modules(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException {
        var result = service.submodules(context, cancelled);
        if (result instanceof RepositorySubmodules.Ready ready) return ready.catalog(); throw failure(result);
    }
    public RepositoryLfs.Catalog lfs(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException {
        var result = service.lfs(context, cancelled);
        if (result instanceof RepositoryLfs.Ready ready) return ready.catalog(); throw failure(result);
    }
    public RepositorySigning.Settings signing(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException {
        var result = service.signing(context, cancelled);
        if (result instanceof RepositorySigning.Ready ready) return ready.settings(); throw failure(result);
    }
    public RepositoryBisect.State bisect(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException {
        var result = service.bisectState(context, cancelled);
        if (result instanceof RepositoryBisect.StateReady ready) return ready.state();
        throw new IOException(result instanceof RepositoryBisect.Failure failed ? failed.message() : "Bisect is unavailable");
    }
    public RepositoryWorktrees.Catalog worktrees(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException {
        var result = service.worktrees(context, cancelled);
        if (result instanceof RepositoryWorktrees.CatalogReady ready) return ready.catalog();
        throw new IOException(result instanceof RepositoryWorktrees.Failure failed ? failed.message() : "Worktrees unavailable");
    }
    public Worktrees worktrees(RepositorySnapshot.Location location, boolean includeCatalog, BooleanSupplier cancelled) throws IOException {
        var context = preparation.context(location, cancelled);
        return new Worktrees(context, includeCatalog ? worktrees(context, cancelled) : null);
    }
    public RepositoryWorktrees.Entry worktree(RepositorySnapshot.Location location, RepositoryWorktrees.Entry selected, BooleanSupplier cancelled) throws IOException {
        var catalog = worktrees(preparation.context(location, cancelled), cancelled);
        if (!catalog.entries().contains(selected) || selected.bare() || selected.missing()) throw new IOException("Worktree changed; Refresh before Open");
        return selected;
    }
    public RepositorySubmodules.Entry submodule(RepositorySubmodules.Catalog previous, RepositorySubmodules.Entry selected, BooleanSupplier cancelled) throws IOException {
        var catalog = modules(preparation.context(previous.context().location(), cancelled), cancelled);
        if (!catalog.version().equals(previous.version()) || !catalog.entries().contains(selected) || !selected.initialized())
            throw new IOException("Submodule changed; Refresh before Open");
        if (selected.path().utf8().isEmpty()) throw new IOException("Submodule path cannot be represented as text on this platform");
        return selected;
    }
    public RepositorySigning.Verification verify(RepositorySnapshot.Location location, RepositoryRefs.Target selected, BooleanSupplier cancelled) throws IOException {
        var context = preparation.context(location, cancelled);
        if (context.head().objectId().isBlank()) throw new IOException("Create the first commit before verification");
        var target = selected == null ? new RepositoryRefs.Target(location, context.head(), "", context.head().objectId(), context.head().objectId()) : selected;
        var result = service.verifySignature(target, cancelled);
        if (result instanceof RepositorySigning.Verified ready) return ready.verification(); throw failure(result);
    }
    public RepositoryChangedText.Page search(RepositoryChangedText.Request request, BooleanSupplier cancelled) throws IOException {
        var result = service.searchChangedText(request, cancelled);
        if (result instanceof RepositoryChangedText.Ready ready) return ready.page(); throw failure(result);
    }
    public RepositoryInspect.Trees trees(RepositoryChangedText.Page page, RepositoryChangedText.Hit hit, BooleanSupplier cancelled) throws IOException {
        var context = preparation.context(page.request().context().location(), cancelled);
        if (!context.head().equals(page.request().context().head())) throw new IOException("History changed; search again");
        var result = service.compareTrees(new RepositoryInspect.Compare(context, hit.parentId(), hit.objectId()), cancelled);
        if (result instanceof RepositoryInspect.TreesReady ready) return ready.trees(); throw failure(result);
    }
    public RepositoryIgnore.Rule ignore(RepositoryBranches.Request context, GitPath path, String file, BooleanSupplier cancelled) throws IOException {
        var result = service.prepareIgnore(context, path, file, cancelled);
        if (result instanceof RepositoryIgnore.Ready ready) return ready.rule();
        throw new IOException(result instanceof RepositoryIgnore.Failure failed ? failed.message() : "Ignore rule unavailable");
    }
    public static String textPathProblem(GitPath selected, boolean requiresText) {
        return selected != null && requiresText && selected.utf8().isEmpty()
            ? "This action requires a UTF-8 path; the selected native filename cannot be used as a text filter" : "";
    }
    public static RepositorySigning.Policy policy(Map<String, String> values, String key) {
        return !values.containsKey(key) ? RepositorySigning.Policy.INHERIT
            : Set.of("true", "yes", "on", "1", "").contains(values.get(key)) ? RepositorySigning.Policy.SIGN : RepositorySigning.Policy.UNSIGNED;
    }
    private static IOException failure(Object result) {
        return new IOException(result instanceof RepositorySubmodules.Failure failed ? failed.message() : result instanceof RepositoryLfs.Failure failed ? failed.message()
            : result instanceof RepositorySigning.Failure failed ? failed.message() : result instanceof RepositoryChangedText.Failure failed ? failed.message()
            : result instanceof RepositoryInspect.Failure failed ? failed.message() : "Git tool is unavailable");
    }
}
