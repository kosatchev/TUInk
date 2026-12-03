package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Network intent, review admission and completion policy shared by frontends. No credential values are retained. */
public final class GitNetworkActions {
    public record Inputs(CatalogResult remotes, RepositoryBranches.CatalogResult branches) {}
    public record RemoteDraft(String name, String fetchUrl, String pushUrl, String warning) {}
    public record Defaults(List<String> remotes, String remote, String source, String destination, String tag,
        List<String> sources, List<String> tags, boolean tagsLimited, boolean setUpstream) {
        public Defaults { remotes = List.copyOf(remotes); sources = List.copyOf(sources); tags = List.copyOf(tags); }
    }
    public record Completion(boolean relevant, boolean keepReview, boolean close, String openDirectory) {}
    public sealed interface Preparation extends GitReadCoordinator.OwnedResult permits Review, Rejected {}
    public record Review(Plan plan) implements Preparation { @Override public void close() { plan.close(); } }
    public record Rejected(String message) implements Preparation { @Override public void close() {} }
    private final RepositoryService service;
    private final GitPreparation preparation;
    public GitNetworkActions(RepositoryService service) {
        this.service = Objects.requireNonNull(service); preparation = new GitPreparation(service);
    }
    public Inputs load(RepositorySnapshot.Location location, boolean branches, BooleanSupplier cancelled) {
        RepositoryBranches.Request context;
        try { context = preparation.context(location, cancelled); }
        catch (IOException changed) { return new Inputs(new Failure(RepositoryService.Problem.COMMAND_FAILED, "Repository context changed"), null); }
        return new Inputs(service.remotes(context, cancelled), branches ? service.branches(context, cancelled) : null);
    }
    public Preparation prepare(Selection selection, Authentication authentication, BooleanSupplier cancelled) {
        var result = service.prepareNetwork(selection, authentication, cancelled);
        return result instanceof PlanReady ready ? new Review(ready.plan()) : new Rejected(failure(result, null));
    }
    public GitActionDecision<Plan> apply(Selection selection, Plan reviewed, Predicate<Plan> dirty) {
        return GitActionDecision.decide(reviewed, reviewed != null && reviewed.selection().equals(selection),
            plan -> plan.changesFiles() && dirty.test(plan));
    }
    public RemoteDraft remote(Catalog catalog, ConfigAction action, String selected) throws IOException {
        if (action == ConfigAction.ADD) return new RemoteDraft("", "", "", "");
        var remote = selected == null ? catalog.remotes().stream().filter(Remote::local).findFirst().orElse(null) : catalog.remote(selected);
        if (remote == null || !remote.local()) throw new IOException("Select a local remote in Remotes");
        String fetch = remote.destination(false), push = remote.destination(true);
        boolean hidden = fetch.contains("***") || push.contains("***");
        return new RemoteDraft(remote.name(), fetch.contains("***") ? "" : fetch,
            push.equals(fetch) || push.contains("***") ? "" : push,
            hidden ? "Credentials are hidden · enter clean URLs; empty Push URL uses Fetch URL" : "");
    }
    public List<String> remotes(Catalog catalog) { return catalog.remotes().stream().filter(Remote::local).map(Remote::name).toList(); }
    public String remote(Catalog catalog, String preferred, String upstream) {
        var names = remotes(catalog);
        if (names.contains(preferred)) return preferred;
        return names.stream().filter(name -> upstream.startsWith(name + "/")).findFirst().orElse(names.isEmpty() ? "" : names.get(0));
    }
    public Defaults defaults(Catalog catalog, RepositoryBranches.CatalogResult branches, Action action,
        RepositoryRefs.Target selected, String preferredRemote) {
        var head = catalog.context().head();
        String branch = head.kind() == RepositorySnapshot.HeadKind.BRANCH ? head.name() : "";
        String source = selected != null && selected.local() ? selected.name() : branch;
        String destination = branch, tag = selected != null && selected.tag() ? selected.name() : "";
        String remote = remote(catalog, preferredRemote, head.upstream());
        if (catalog.upstreamRemote().equals(remote) && !catalog.upstreamRef().isEmpty())
            destination = catalog.upstreamRef().replaceFirst("^refs/heads/", "");
        if (selected != null && selected.remote()) for (String name : remotes(catalog)) {
            if (selected.name().startsWith(name + "/")) { remote = name; destination = selected.name().substring(name.length() + 1); break; }
        }
        List<String> tags = List.of(), sources = List.of(); boolean limited = false;
        if (branches instanceof RepositoryBranches.CatalogReady ready) {
            tags = ready.catalog().tags().stream().map(RepositoryBranches.Tag::name).toList(); limited = ready.catalog().truncated();
            if (action == Action.PUSH_TAGS) sources = tags;
            else if (action == Action.PUSH || action == Action.PUSH_LEASE)
                sources = ready.catalog().refs().stream().filter(ref -> ref.scope() == RepositoryBranches.Scope.LOCAL).map(RepositoryBranches.Ref::name).toList();
        }
        if (!sources.isEmpty()) {
            if (action == Action.PUSH_TAGS) { if (!sources.contains(tag)) tag = sources.get(0); }
            else if (!sources.contains(source)) source = sources.get(0);
        }
        return new Defaults(remotes(catalog), remote, source, destination, tag, sources, tags, limited, false);
    }
    public Defaults resume(Defaults fresh, Selection previous) throws IOException {
        if (!previous.remote().isEmpty() && !fresh.remotes().contains(previous.remote()))
            throw new IOException("Selected remote changed or disappeared; Review again");
        String source = previous.sourceRef().replaceFirst("^refs/heads/", "");
        String tag = previous.tags().isEmpty() ? fresh.tag() : previous.tags().get(0);
        String selected = previous.action() == Action.PUSH_TAGS ? tag : source;
        if (!fresh.sources().isEmpty() && !fresh.sources().contains(selected))
            throw new IOException("Selected source changed or disappeared; Review again");
        return new Defaults(fresh.remotes(), previous.remote(), source,
            previous.destinationRef().replaceFirst("^refs/(heads|tags)/", ""), tag, fresh.sources(), fresh.tags(), fresh.tagsLimited(), previous.setUpstream());
    }
    public Defaults refresh(Defaults fresh, Action action, String source, String destination, String tag, boolean setUpstream) {
        if (!fresh.sources().isEmpty()) {
            if (action == Action.PUSH_TAGS) { if (!fresh.sources().contains(tag)) tag = fresh.sources().get(0); }
            else if (!fresh.sources().contains(source)) source = fresh.sources().get(0);
        }
        return new Defaults(fresh.remotes(), fresh.remote(), source, destination, tag, fresh.sources(), fresh.tags(), fresh.tagsLimited(), setUpstream);
    }
    public Completion finished(RepositoryWrite.Request request, RepositoryWrite.Result result) {
        if (!(request instanceof Plan || request instanceof Change || request instanceof Creation)) return new Completion(false, false, false, null);
        boolean keep = request instanceof Plan plan && plan.selection().action() == Action.PUSH_LEASE && !result.succeeded();
        String directory = result.succeeded() && request instanceof Creation creation && creation.openAfter() ? creation.directory() : null;
        return new Completion(true, keep, result.succeeded(), directory);
    }
    /** Worker exceptions may contain secret-bearing process arguments; only provider diagnostics cross this boundary. */
    public static String failure(Object value, Exception failure) {
        return value instanceof Failure failed ? failed.message() : failure == null ? "Git network request is unavailable" : "Git network request failed";
    }
}
