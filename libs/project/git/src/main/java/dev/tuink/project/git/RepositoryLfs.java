package dev.tuink.project.git;

import java.util.List;

/** Native LFS owns its objects and transport; tracking never migrates history. */
public final class RepositoryLfs {
    private RepositoryLfs() {}
    public enum Action { TRACK, UNTRACK, FETCH, PULL }
    public record Entry(GitPath path,String objectId,long size,boolean contentPresent,boolean objectAvailable) {}
    public record Catalog(RepositoryBranches.Request context,boolean installed,String version,
            List<Entry> entries,List<String> patterns,String stateVersion,String message) {
        public Catalog { entries=List.copyOf(entries);patterns=List.copyOf(patterns); }
    }
    public record Spec(Catalog catalog,Action action,String value) {}
    public record Plan(Spec spec,RepositoryLocal.Lease lease,String beforeDomain,List<String> details)
            implements RepositoryLocal.Request {
        public Plan { details=List.copyOf(details); }
        public boolean changesFiles(){return spec.action()!=Action.FETCH;}
        public String label(){return "LFS · "+spec.action().name().toLowerCase(java.util.Locale.ROOT);}
        public String target(){return spec.value();}
    }
    public sealed interface Result permits Ready,Prepared,Failure {}
    public record Ready(Catalog catalog) implements Result {}
    public record Prepared(Plan plan) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
