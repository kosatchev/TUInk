package dev.tuink.project.git;

import java.util.List;

/** A child checkout is distinct from the parent's staged gitlink. */
public final class RepositorySubmodules {
    private RepositorySubmodules() {}
    public enum Action { INITIALIZE, UPDATE }
    public record Entry(GitPath path, String name, String targetId, String currentId,
            String url, boolean registered, boolean initialized, boolean dirty, boolean conflicted, String version) {}
    public record Catalog(RepositoryBranches.Request context, List<Entry> entries, String version) {
        public Catalog { entries=List.copyOf(entries); }
    }
    public record Spec(Catalog catalog, Entry entry, Action action) {}
    public record Plan(Spec spec, RepositoryLocal.Lease lease, String beforeDomain,String protectedConfigVersion,
            List<String> details) implements RepositoryLocal.Request {
        public Plan { details=List.copyOf(details); }
        public boolean changesFiles(){return spec.action()==Action.UPDATE;}
        public String label(){return spec.action()==Action.UPDATE?"Update submodule":"Initialize submodule";}
        public String target(){return spec.entry().path().label()+" @"+spec.entry().targetId();}
    }
    public sealed interface Result permits Ready, Prepared, Failure {}
    public record Ready(Catalog catalog) implements Result {}
    public record Prepared(Plan plan) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
