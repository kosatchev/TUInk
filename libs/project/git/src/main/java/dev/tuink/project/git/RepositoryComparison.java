package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;

import java.util.List;
import dev.tuink.editor.diff.TextComparison.Row;
import java.util.Objects;

/** Immutable saved-data comparison. Line numbers are zero based; -1 means no corresponding line. */
public final class RepositoryComparison {
    private RepositoryComparison() {}
    public enum Kind {
        STAGED("HEAD → Index"), UNSTAGED("Index → Working tree");
        private final String label;
        Kind(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Request(RepositorySnapshot.Location location, RepositorySnapshot.Head head,
        RepositorySnapshot.Entry entry, Kind kind) {
        public Request { Objects.requireNonNull(location); Objects.requireNonNull(head); Objects.requireNonNull(entry); Objects.requireNonNull(kind); }
    }
    public record Version(String head, String index, String diskDigest, long diskSize) {
        public Version { Objects.requireNonNull(head); Objects.requireNonNull(index); Objects.requireNonNull(diskDigest); }
    }
    public record Source(String uri, String digest, long byteSize, List<String> lines) {
        public Source { Objects.requireNonNull(uri); Objects.requireNonNull(digest); lines = List.copyOf(lines); }
    }
    public record Snapshot(Request request, Version version, List<Row> rows, List<Integer> hunks,
        Source source, boolean detailLimited, String notice) implements RepositoryDiff {
        public Snapshot {
            Objects.requireNonNull(request); Objects.requireNonNull(version); rows = List.copyOf(rows);
            hunks = List.copyOf(hunks); Objects.requireNonNull(notice);
        }
        @Override public RepositorySnapshot.Location location() { return request.location(); }
        @Override public GitPath path() { return request.entry().path(); }
        @Override public String label() { return request.kind().label(); }
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Snapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
