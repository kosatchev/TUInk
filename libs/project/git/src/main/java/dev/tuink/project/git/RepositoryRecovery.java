package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Reflog selections retain immutable objects; reset never follows a moving selector. */
public final class RepositoryRecovery {
    private RepositoryRecovery() {}
    public enum Mode {
        SOFT("Soft"), MIXED("Mixed"), HARD("Hard");
        private final String label;
        Mode(String label) { this.label=label; }
        public String label() { return label; }
    }
    public record Entry(String objectId,String selector,long timestamp,String message,String name,String email) {
        public Entry { Objects.requireNonNull(objectId);Objects.requireNonNull(selector);Objects.requireNonNull(message);Objects.requireNonNull(name);Objects.requireNonNull(email); }
    }
    public record Catalog(RepositorySnapshot snapshot,String ref,List<Entry> entries,String version,boolean truncated,int limit) {
        public Catalog { Objects.requireNonNull(snapshot);Objects.requireNonNull(ref);entries=List.copyOf(entries);Objects.requireNonNull(version); }
    }
    public record Spec(RepositoryBranches.Request context,Mode mode,String source) {
        public Spec { Objects.requireNonNull(context);Objects.requireNonNull(mode);Objects.requireNonNull(source); }
    }
    public record Plan(Spec spec,RepositoryMerge.State before,String targetId,String targetTree,List<GitPath> paths,String workingVersion)
            implements RepositoryWrite.Request {
        public Plan { Objects.requireNonNull(spec);Objects.requireNonNull(before);Objects.requireNonNull(targetId);Objects.requireNonNull(targetTree);paths=List.copyOf(paths);Objects.requireNonNull(workingVersion); }
        @Override public RepositorySnapshot.Location location() { return spec.context().location(); }
        @Override public RepositorySnapshot.Head head() { return spec.context().head(); }
        @Override public String label() { return "Reset · "+spec.mode().label(); }
        @Override public String target() { return spec.source()+" @"+targetId; }
        public boolean changesFiles() { return spec.mode()==Mode.HARD; }
    }
    public sealed interface CatalogResult permits CatalogReady,Failure {}
    public sealed interface PlanResult permits PlanReady,Failure {}
    public record CatalogReady(Catalog catalog) implements CatalogResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem,String message) implements CatalogResult,PlanResult {}
}
