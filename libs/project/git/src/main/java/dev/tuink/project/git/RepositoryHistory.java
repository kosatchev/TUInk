package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Paged commit history and immutable historical content, independent of live documents. */
public final class RepositoryHistory {
    private RepositoryHistory() {}
    public static final int MAX_PAGE_SIZE = 200, MAX_COMMITS = 5000;
    /** A null branch selects the captured HEAD, including detached and unborn states. */
    public record Target(RepositoryBranches.Request context, RepositoryBranches.Ref branch) {
        public Target { Objects.requireNonNull(context); }
        public String objectId() { return branch == null ? context.head().objectId() : branch.objectId(); }
        public String label() { return branch == null ? context.head().label() : GitPath.display(branch.name()); }
    }
    public record PageRequest(Target target, int offset, int size, String traversalVersion) {
        public PageRequest {
            Objects.requireNonNull(target); Objects.requireNonNull(traversalVersion);
            if (offset < 0 || offset >= MAX_COMMITS || size < 1 || size > MAX_PAGE_SIZE || offset + size > MAX_COMMITS
                || offset > 0 && !traversalVersion.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid history page");
        }
        public static PageRequest first(Target target) { return new PageRequest(target, 0, 100, ""); }
    }
    public record Commit(String objectId, List<String> parents, String author, String authoredAt, String subject) {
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
    public record FileDiff(FileRequest request, RepositoryDiff.Text text) implements RepositoryDiff {
        public FileDiff { Objects.requireNonNull(request); Objects.requireNonNull(text); }
        @Override public RepositorySnapshot.Location location() { return request.files().request().target().context().location(); }
        @Override public GitPath path() { return request.change().path(); }
        @Override public String label() { return request.files().label(); }
        @Override public List<RepositoryComparison.Row> rows() { return text.rows(); }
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
