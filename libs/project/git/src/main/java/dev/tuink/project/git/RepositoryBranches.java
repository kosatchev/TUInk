package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;

import java.util.List;
import java.util.Objects;

/** Local observations of refs and immutable tree comparisons; none of these operations changes HEAD. */
public final class RepositoryBranches {
    private RepositoryBranches() {}
    public enum Scope { LOCAL, REMOTE }
    public enum Tracking { NONE, KNOWN, GONE }
    public enum Mode {
        TIPS("Between tips"), MERGE_BASE("From merge base");
        private final String label;
        Mode(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Request(RepositorySnapshot.Location location, RepositorySnapshot.Head head) {
        public Request { Objects.requireNonNull(location); Objects.requireNonNull(head); }
    }
    public record Ref(String fullName, String name, String objectId, Scope scope, String subject,
        String committedAt, String upstream, Tracking tracking, long ahead, long behind) {
        public Ref {
            Objects.requireNonNull(fullName); Objects.requireNonNull(name); Objects.requireNonNull(objectId); Objects.requireNonNull(scope);
            Objects.requireNonNull(subject); Objects.requireNonNull(committedAt); Objects.requireNonNull(upstream); Objects.requireNonNull(tracking);
            if (!(fullName.startsWith("refs/heads/") || fullName.startsWith("refs/remotes/")) || fullName.indexOf('\0') >= 0
                || !objectId.matches("[0-9a-f]{40}|[0-9a-f]{64}") || ahead < 0 || behind < 0) throw new IllegalArgumentException("Invalid branch identity");
        }
    }
    /** A tag identity is the ref's object; commitObjectId is its recursively peeled commit. */
    public record Tag(String fullName, String name, String objectId, String commitObjectId) {
        public Tag {
            Objects.requireNonNull(fullName); Objects.requireNonNull(name);
            if (!fullName.startsWith("refs/tags/") || fullName.indexOf('\0') >= 0
                || objectId == null || !objectId.matches("[0-9a-f]{40}|[0-9a-f]{64}")
                || commitObjectId == null || !commitObjectId.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid commit tag");
        }
    }
    public record Catalog(Request request, List<Ref> refs, List<Tag> tags, boolean truncated, int omittedNonCommitRefs) {
        public Catalog(Request request, List<Ref> refs, boolean truncated, int omittedNonCommitRefs) {
            this(request, refs, List.of(), truncated, omittedNonCommitRefs);
        }
        public Catalog { Objects.requireNonNull(request); refs = List.copyOf(refs); tags = List.copyOf(tags); }
    }
    public record ComparisonRequest(Request context, Ref selected, Mode mode) {
        public ComparisonRequest { Objects.requireNonNull(context); Objects.requireNonNull(selected); Objects.requireNonNull(mode); }
        public String label() { return context.head().label() + " → " + GitPath.display(selected.name()) + " · " + mode.label(); }
    }
    public enum ChangeKind { ADDED, MODIFIED, DELETED, RENAMED, COPIED, TYPE_CHANGED }
    public record Change(ChangeKind kind, GitPath beforePath, GitPath afterPath,
        String beforeMode, String afterMode, String beforeObject, String afterObject) {
        public Change {
            Objects.requireNonNull(kind); Objects.requireNonNull(beforeMode); Objects.requireNonNull(afterMode);
            Objects.requireNonNull(beforeObject); Objects.requireNonNull(afterObject);
            if (beforePath == null && afterPath == null) throw new IllegalArgumentException("A change requires a path");
        }
        public GitPath path() { return afterPath == null ? beforePath : afterPath; }
    }
    public record Comparison(ComparisonRequest request, String baseObject, String targetObject, List<Change> changes, boolean truncated) {
        public Comparison { Objects.requireNonNull(request); Objects.requireNonNull(baseObject); Objects.requireNonNull(targetObject); changes = List.copyOf(changes); }
    }
    public record FileRequest(Comparison comparison, Change change) {
        public FileRequest {
            Objects.requireNonNull(comparison); Objects.requireNonNull(change);
            if (!comparison.changes().contains(change)) throw new IllegalArgumentException("File is not in this comparison");
        }
    }
    public record FileDiff(FileRequest request, TextComparison text) implements RepositoryDiff {
        public FileDiff { Objects.requireNonNull(request); Objects.requireNonNull(text); }
        @Override public RepositorySnapshot.Location location() { return request.comparison().request().context().location(); }
        @Override public GitPath path() { return request.change().path(); }
        @Override public String label() { return request.comparison().request().label(); }
        @Override public List<TextComparison.Row> rows() { return text.rows(); }
        @Override public List<Integer> hunks() { return text.hunks(); }
        @Override public boolean detailLimited() { return text.detailLimited(); }
        @Override public String notice() { return text.notice(); }
    }
    public sealed interface CatalogResult permits CatalogReady, Failure, Cancelled {}
    public sealed interface ComparisonResult permits ComparisonReady, Failure, Cancelled {}
    public sealed interface FileResult permits FileReady, Failure, Cancelled {}
    public record CatalogReady(Catalog catalog) implements CatalogResult { public CatalogReady { Objects.requireNonNull(catalog); } }
    public record ComparisonReady(Comparison comparison) implements ComparisonResult { public ComparisonReady { Objects.requireNonNull(comparison); } }
    public record FileReady(FileDiff diff) implements FileResult { public FileReady { Objects.requireNonNull(diff); } }
    public record Failure(RepositoryService.Problem problem, String message) implements CatalogResult, ComparisonResult, FileResult {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements CatalogResult, ComparisonResult, FileResult {}
}
