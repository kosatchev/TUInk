package dev.tuink.project.git;

import java.util.*;

/** Worktree identity comes from native Git, including locked and missing entries. */
public final class RepositoryWorktrees {
    private RepositoryWorktrees() {}
    public enum Action { CREATE, MOVE, LOCK, UNLOCK, REMOVE, REPAIR, PRUNE }
    public record Entry(String directory,String objectId,String branch,boolean bare,boolean main,boolean locked,
            String lockReason,String prunableReason,boolean missing) {}
    public record Catalog(RepositorySnapshot snapshot,List<Entry> entries,String version) {
        public Catalog { entries=List.copyOf(entries); }
    }
    public record Spec(Catalog catalog,Action action,Entry entry,String path,String source,String newBranch,String reason) {}
    public record Plan(Spec spec,RepositoryLocal.Lease lease,String targetId,String targetVersion,String beforeDomain,List<String> details)
            implements RepositoryLocal.Request {
        public Plan { details=List.copyOf(details); }
        public boolean changesFiles(){return false;}
        public String label(){return "Worktree · "+spec.action().name().toLowerCase(Locale.ROOT);}
        public String target(){return spec.path().isBlank()?spec.entry()==null?"Missing unlocked records":spec.entry().directory():spec.path();}
    }
    public sealed interface CatalogResult permits CatalogReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record CatalogReady(Catalog catalog) implements CatalogResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements CatalogResult,PlanResult {}
}
