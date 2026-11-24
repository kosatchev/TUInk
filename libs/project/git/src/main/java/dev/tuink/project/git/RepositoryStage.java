package dev.tuink.project.git;

import java.util.Objects;

/** Stage a pinned saved file; editor buffers are never inputs to this operation. */
public final class RepositoryStage {
    private RepositoryStage() {}

    public static final int MAX_SAVED_BYTES = 32 * 1024 * 1024;

    public sealed interface AutoStageResult permits AutoStaged, AutoStageSkipped, AutoStageFailed {}
    public record AutoStaged() implements AutoStageResult {}
    public record AutoStageSkipped() implements AutoStageResult {}
    public record AutoStageFailed(String message) implements AutoStageResult {}

    public enum Action { STAGE, UNSTAGE }
    public record Request(RepositoryComparison.Request comparison, RepositoryComparison.Version version, Action action, String mode) implements RepositoryWrite.Request {
        public Request { Objects.requireNonNull(comparison); Objects.requireNonNull(version); Objects.requireNonNull(action); Objects.requireNonNull(mode); }
        public Request(RepositoryComparison.Request comparison, RepositoryComparison.Version version) { this(comparison, version, Action.STAGE, ""); }
        public Request(RepositoryComparison.Request comparison, RepositoryComparison.Version version, Action action) { this(comparison, version, action, ""); }
        public Request(RepositoryComparison.Snapshot snapshot) { this(snapshot.request(), snapshot.version(), Action.STAGE, ""); }
        public dev.tuink.project.git.RepositorySnapshot.Location location() { return comparison.location(); }
        public dev.tuink.project.git.RepositorySnapshot.Head head() { return comparison.head(); }
        public String label() { return action == Action.STAGE ? "Stage saved version" : "Unstage file"; }
        public String target() { return comparison.entry().path().label(); }
        public boolean applicable() {
            var entry = comparison.entry();
            return !entry.conflict() && !entry.submodule().present() && (action == Action.UNSTAGE
                ? comparison.kind() == RepositoryComparison.Kind.STAGED && entry.staged()
                : comparison.kind() == RepositoryComparison.Kind.UNSTAGED && (entry.unstaged() || entry.untracked()
                    || entry.index() == RepositorySnapshot.Change.NONE && entry.workTree() == RepositorySnapshot.Change.NONE && !version.index().isEmpty())
                    && (version.diskSize() >= 0 || entry.workTree() == RepositorySnapshot.Change.DELETED));
        }
    }

    public record Batch(java.util.List<Request> files, Action action) implements RepositoryWrite.Request {
        public Batch {
            files = java.util.List.copyOf(files); Objects.requireNonNull(action);
            if (files.isEmpty() || files.size() > 10000) throw new IllegalArgumentException("Invalid batch index operation");
            var first = files.get(0);
            for (var file : files) if (file.action() != action || !file.location().equals(first.location()) || !file.head().equals(first.head()))
                throw new IllegalArgumentException("Mixed batch index context");
        }
        public RepositorySnapshot.Location location() { return files.get(0).location(); }
        public RepositorySnapshot.Head head() { return files.get(0).head(); }
        public String label() { return action == Action.STAGE ? "Stage all saved changes" : "Unstage all"; }
        public String target() { return files.size() + " files"; }
    }
    public sealed interface Preparation permits Prepared, BatchPrepared, Failure {}
    public record BatchPrepared(Batch request) implements Preparation { public BatchPrepared { Objects.requireNonNull(request); } }
    public record Prepared(Request request) implements Preparation { public Prepared { Objects.requireNonNull(request); } }
    public sealed interface Result permits Staged, Failure {}
    public record Staged(Request request, String objectId) implements Result {
        public Staged { Objects.requireNonNull(request); Objects.requireNonNull(objectId); }
    }
    /** A failed preparation does not publish its candidate index. */
    public record Failure(RepositoryService.Problem problem, String message) implements Result, Preparation {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    /** Observed state of the selected index entry, independently of process exit or a Stop request. */
    public enum Outcome { APPLIED, UNCHANGED, CHANGED, UNKNOWN }
    public record State(Outcome outcome, RepositorySnapshot snapshot, String indexEntry, String notice) {
        public State { Objects.requireNonNull(outcome); Objects.requireNonNull(indexEntry); Objects.requireNonNull(notice); }
        public static State unknown(String notice) { return new State(Outcome.UNKNOWN, null, "", notice); }
    }
    public record Execution(Result result, State state, boolean stopRequested, String desiredIndexEntry) {
        public Execution { Objects.requireNonNull(result); Objects.requireNonNull(state); Objects.requireNonNull(desiredIndexEntry); }
    }
}
