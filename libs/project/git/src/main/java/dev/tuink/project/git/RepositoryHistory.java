package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;

import java.util.List;
import java.util.Objects;

/** Paged commit history and immutable historical content, independent of live documents. */
public final class RepositoryHistory {
    private RepositoryHistory() {}
    public static final int MAX_PAGE_SIZE = 200, MAX_COMMITS = 5000, MAX_REFS = 512;
    public enum Scope { SELECTED, ALL_BRANCHES, LOCAL_BRANCHES, REMOTE_BRANCHES }
    public enum Order { TOPOLOGICAL, CHRONOLOGICAL }
    /** Captured branch/tag refs decorate the graph and pin the roots of each category traversal. */
    public record Target(RepositoryBranches.Request context, RepositoryBranches.Ref branch,
        Scope scope, List<RepositoryBranches.Ref> refs, boolean refsTruncated,
        RepositoryBranches.Tag tag, List<RepositoryBranches.Tag> tags, Order order) {
        public Target(RepositoryBranches.Request context, RepositoryBranches.Ref branch) {
            this(context, branch, Scope.SELECTED, List.of(), false);
        }
        public Target(RepositoryBranches.Request context, RepositoryBranches.Ref branch,
            Scope scope, List<RepositoryBranches.Ref> refs, boolean refsTruncated) {
            this(context, branch, scope, refs, refsTruncated, null, List.of(), Order.TOPOLOGICAL);
        }
        public Target {
            Objects.requireNonNull(context); Objects.requireNonNull(scope); Objects.requireNonNull(order);
            refs = List.copyOf(refs); tags = List.copyOf(tags);
            if (branch != null && tag != null) throw new IllegalArgumentException("Choose one history reference");
            if (refs.size() + tags.size() > MAX_REFS) throw new IllegalArgumentException("Too many history references");
            if (refs.stream().map(RepositoryBranches.Ref::fullName).distinct().count() != refs.size())
                throw new IllegalArgumentException("Duplicate history reference");
            if (tags.stream().map(RepositoryBranches.Tag::fullName).distinct().count() != tags.size())
                throw new IllegalArgumentException("Duplicate history tag");
        }
        public static Target captured(RepositoryBranches.Catalog catalog, RepositoryBranches.Ref branch,
            RepositoryBranches.Tag tag, Scope scope, Order order) {
            int branches = Math.min(MAX_REFS, catalog.refs().size());
            int tags = Math.min(MAX_REFS - branches, catalog.tags().size());
            return new Target(catalog.request(), branch, scope, catalog.refs().subList(0, branches),
                catalog.truncated() || branches < catalog.refs().size() || tags < catalog.tags().size(),
                tag, catalog.tags().subList(0, tags), order);
        }
        public String objectId() { return tag != null ? tag.commitObjectId() : branch == null ? context.head().objectId() : branch.objectId(); }
        public String label() {
            return switch (scope) {
                case ALL_BRANCHES -> "All branches"; case LOCAL_BRANCHES -> "All local branches"; case REMOTE_BRANCHES -> "All remote branches";
                case SELECTED -> tag != null ? GitPath.display(tag.name()) : branch == null ? context.head().label() : GitPath.display(branch.name());
            };
        }
        public Target withScope(Scope value) { return new Target(context, branch, value, refs, refsTruncated, tag, tags, order); }
        public Target withOrder(Order value) { return new Target(context, branch, scope, refs, refsTruncated, tag, tags, value); }
        public List<String> roots() {
            if (scope == Scope.SELECTED) return objectId().isEmpty() ? List.of() : List.of(objectId());
            var roots = new java.util.LinkedHashSet<String>();
            if (scope == Scope.ALL_BRANCHES) {
                if (!context.head().objectId().isEmpty()) roots.add(context.head().objectId());
                if (!objectId().isEmpty()) roots.add(objectId());
            }
            for (var ref : refs) if (scope == Scope.ALL_BRANCHES
                || scope == Scope.LOCAL_BRANCHES && ref.scope() == RepositoryBranches.Scope.LOCAL
                || scope == Scope.REMOTE_BRANCHES && ref.scope() == RepositoryBranches.Scope.REMOTE) roots.add(ref.objectId());
            return List.copyOf(roots);
        }
    }
    public record PageRequest(Target target, int offset, int size, String traversalVersion) {
        public PageRequest {
            Objects.requireNonNull(target); Objects.requireNonNull(traversalVersion);
            if (offset < 0 || offset >= MAX_COMMITS || size < 1 || size > MAX_PAGE_SIZE || offset + size > MAX_COMMITS
                || offset > 0 && !traversalVersion.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid history page");
        }
        public static PageRequest first(Target target) { return new PageRequest(target, 0, 100, ""); }
    }
    public record Commit(String objectId, List<String> parents, String author, String authoredAt, String subject, boolean shallowBoundary) {
        public Commit(String objectId, List<String> parents, String author, String authoredAt, String subject) {
            this(objectId, parents, author, authoredAt, subject, false);
        }
        public Commit {
            oid(objectId); parents = List.copyOf(parents); parents.forEach(RepositoryHistory::oid);
            Objects.requireNonNull(author); Objects.requireNonNull(authoredAt); Objects.requireNonNull(subject);
        }
    }
    public record Page(PageRequest request, List<Commit> commits, boolean hasMore, boolean shallow, String traversalVersion) {
        public Page {
            Objects.requireNonNull(request); commits = List.copyOf(commits); Objects.requireNonNull(traversalVersion);
            if (commits.size() > request.size()) throw new IllegalArgumentException("Oversized history page");
        }
    }
    public record CommitRequest(Page page, Commit commit) {
        public CommitRequest {
            Objects.requireNonNull(page); Objects.requireNonNull(commit);
            if (!page.commits().contains(commit)) throw new IllegalArgumentException("Commit is not in this page");
        }
        public Target target() { return page.request().target(); }
    }
    /** baseObject is empty only for a root commit; merge commits use the first actual parent. */
    public record CommitFiles(CommitRequest request, String baseObject, List<String> parents, List<RepositoryBranches.Change> changes, boolean truncated) {
        public CommitFiles {
            Objects.requireNonNull(request); Objects.requireNonNull(baseObject); parents = List.copyOf(parents); changes = List.copyOf(changes);
            if (!baseObject.isEmpty()) oid(baseObject);
        }
        public String label() { return "Commit " + request.commit().objectId().substring(0, 12) + (parents.size() > 1 ? " · first parent" : parents.isEmpty() ? " · root" : ""); }
    }
    public record FileRequest(CommitFiles files, RepositoryBranches.Change change) {
        public FileRequest {
            Objects.requireNonNull(files); Objects.requireNonNull(change);
            if (!files.changes().contains(change)) throw new IllegalArgumentException("File is not in this commit");
        }
    }
    public record FileDiff(FileRequest request, TextComparison text) implements RepositoryDiff {
        public FileDiff { Objects.requireNonNull(request); Objects.requireNonNull(text); }
        @Override public RepositorySnapshot.Location location() { return request.files().request().target().context().location(); }
        @Override public GitPath path() { return request.change().path(); }
        @Override public String label() { return request.files().label(); }
        @Override public List<TextComparison.Row> rows() { return text.rows(); }
        @Override public List<Integer> hunks() { return text.hunks(); }
        @Override public boolean detailLimited() { return text.detailLimited(); }
        @Override public String notice() { return text.notice(); }
    }
    public enum Side { BEFORE, AFTER }
    public record VersionRequest(FileRequest file, Side side) {
        public VersionRequest { Objects.requireNonNull(file); Objects.requireNonNull(side); }
    }
    public record Version(VersionRequest request, String commitObject, GitPath path, String blobObject, String mode,
        List<String> lines, String notice) {
        public Version {
            Objects.requireNonNull(request); oid(commitObject); Objects.requireNonNull(path); Objects.requireNonNull(blobObject);
            Objects.requireNonNull(mode); lines = List.copyOf(lines); Objects.requireNonNull(notice);
        }
    }
    public sealed interface PageResult permits PageReady, Failure, Cancelled {}
    public sealed interface FilesResult permits FilesReady, Failure, Cancelled {}
    public sealed interface DiffResult permits DiffReady, Failure, Cancelled {}
    public sealed interface VersionResult permits VersionReady, Failure, Cancelled {}
    public record PageReady(Page page) implements PageResult { public PageReady { Objects.requireNonNull(page); } }
    public record FilesReady(CommitFiles files) implements FilesResult { public FilesReady { Objects.requireNonNull(files); } }
    public record DiffReady(FileDiff diff) implements DiffResult { public DiffReady { Objects.requireNonNull(diff); } }
    public record VersionReady(Version version) implements VersionResult { public VersionReady { Objects.requireNonNull(version); } }
    public record Failure(RepositoryService.Problem problem, String message) implements PageResult, FilesResult, DiffResult, VersionResult {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements PageResult, FilesResult, DiffResult, VersionResult {}
    private static void oid(String value) {
        if (value == null || !value.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid commit identity");
    }
}
