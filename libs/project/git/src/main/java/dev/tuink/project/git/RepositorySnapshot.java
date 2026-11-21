package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Saved repository data only. A document's buffer, dirty flag and savepoint have separate owners. */
public record RepositorySnapshot(Location location, Head head, List<Entry> entries, boolean truncated, String physicalWorkingFolder) {
    public RepositorySnapshot(Location location, Head head, List<Entry> entries, boolean truncated) {
        this(location, head, entries, truncated, location.workTree());
    }
    public RepositorySnapshot {
        Objects.requireNonNull(location); Objects.requireNonNull(head); entries = List.copyOf(entries); Objects.requireNonNull(physicalWorkingFolder);
    }

    /** URI identities distinguish a shared repository from each worktree's administration and files. */
    public record Location(String workTree, String gitDirectory, String commonDirectory) {
        public Location { Objects.requireNonNull(workTree); Objects.requireNonNull(gitDirectory); Objects.requireNonNull(commonDirectory); }
    }
    public enum HeadKind { BRANCH, DETACHED, UNBORN }
    public record Head(HeadKind kind, String name, String objectId, String upstream, long ahead, long behind) {
        public Head {
            Objects.requireNonNull(kind); Objects.requireNonNull(name); Objects.requireNonNull(objectId); Objects.requireNonNull(upstream);
            if (ahead < 0 || behind < 0) throw new IllegalArgumentException("Negative branch divergence");
        }
        public String label() {
            return switch (kind) {
                case BRANCH -> GitPath.display(name);
                case UNBORN -> GitPath.display(name) + " (no commits)";
                case DETACHED -> "detached " + objectId.substring(0, Math.min(12, objectId.length()));
            };
        }
    }
    public enum Change { NONE, ADDED, MODIFIED, DELETED, RENAMED, COPIED, TYPE_CHANGED, UNMERGED, UNTRACKED }
    public record Submodule(boolean present, boolean commitChanged, boolean trackedDirty, boolean untrackedDirty) {
        public static final Submodule NONE = new Submodule(false, false, false, false);
    }
    public record Entry(GitPath path, GitPath originalPath, Change index, Change workTree, boolean conflict, Submodule submodule) {
        public Entry { Objects.requireNonNull(path); Objects.requireNonNull(index); Objects.requireNonNull(workTree); Objects.requireNonNull(submodule); }
        public boolean staged() { return index != Change.NONE && index != Change.UNTRACKED; }
        public boolean unstaged() { return workTree != Change.NONE && workTree != Change.UNTRACKED; }
        public boolean untracked() { return workTree == Change.UNTRACKED; }
    }
}
