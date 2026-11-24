package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;

import java.util.List;
import java.util.Objects;

/** History of one file at a pinned HEAD or local branch set, including earlier names. No live document ownership. */
public final class RepositoryFileHistory {
    private RepositoryFileHistory() {}
    public static final int MAX_TEXT = 1024 * 1024, MAX_LINES = 12000, MAX_LINE = 65536;
    public enum View {
        CURRENT("Current branch"), ALL_LOCAL("All local branches"), LATEST_LOCAL("Latest per branch");
        private final String label;
        View(String label) { this.label = label; }
        public String label() { return label; }
    }
    public enum CompareMode {
        CURRENT("Diff to current"), PREVIOUS("Diff to previous");
        private final String label;
        CompareMode(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Target(RepositoryBranches.Request context, GitPath path, View view,RepositoryHistory.Filters filters) {
        public Target(RepositoryBranches.Request context,GitPath path,View view){this(context,path,view,RepositoryHistory.Filters.NONE);}
        public Target(RepositoryBranches.Request context, GitPath path) { this(context, path, View.CURRENT); }
        public Target { Objects.requireNonNull(context); Objects.requireNonNull(path); Objects.requireNonNull(view);Objects.requireNonNull(filters); }
        public Target withView(View value) { return new Target(context, path, value,filters); }
        public Target withFilters(RepositoryHistory.Filters value){return new Target(context,path,view,value);}
    }
    public record PageRequest(Target target, int offset, int size, String traversalVersion) {
        public PageRequest {
            Objects.requireNonNull(target); Objects.requireNonNull(traversalVersion);
            if (offset < 0 || offset >= RepositoryHistory.MAX_COMMITS || size < 1 || size > RepositoryHistory.MAX_PAGE_SIZE
                || offset + size > RepositoryHistory.MAX_COMMITS || offset > 0 && !traversalVersion.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid file history page");
        }
        public static PageRequest first(Target target) { return new PageRequest(target, 0, 100, ""); }
    }
    public record Entry(RepositoryHistory.Commit commit, RepositoryBranches.Change change, List<String> branches) {
        public Entry(RepositoryHistory.Commit commit, RepositoryBranches.Change change) { this(commit, change, List.of()); }
        public Entry { Objects.requireNonNull(commit); Objects.requireNonNull(change); branches = List.copyOf(branches); }
    }
    public record Page(PageRequest request, List<Entry> entries, boolean hasMore, String traversalVersion, List<String> absentBranches,boolean filterLimited) {
        public Page(PageRequest request,List<Entry> entries,boolean hasMore,String traversalVersion,List<String> absentBranches){this(request,entries,hasMore,traversalVersion,absentBranches,false);}
        public Page(PageRequest request, List<Entry> entries, boolean hasMore, String traversalVersion) {
            this(request, entries, hasMore, traversalVersion, List.of());
        }
        public Page {
            Objects.requireNonNull(request); entries = List.copyOf(entries); Objects.requireNonNull(traversalVersion);
            absentBranches = List.copyOf(absentBranches);
            if (entries.size() > request.size()) throw new IllegalArgumentException("Oversized file history page");
            if (absentBranches.size() > RepositoryHistory.MAX_REFS) throw new IllegalArgumentException("Too many absent branches");
        }
    }
    public record EntryRequest(Page page, Entry entry) {
        public EntryRequest {
            Objects.requireNonNull(page); Objects.requireNonNull(entry);
            if (!page.entries().contains(entry)) throw new IllegalArgumentException("Entry is not in this file history page");
        }
        public Target target() { return page.request().target(); }
    }
    /** Exact immutable blob bytes. Decoding belongs to the consumer's document-format policy. */
    public record Content(byte[] bytes, String blobObject, String label) {
        public Content { bytes = bytes.clone(); Objects.requireNonNull(blobObject); Objects.requireNonNull(label); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }
    public record ContentRequest(EntryRequest selected, boolean previous) {
        public ContentRequest { Objects.requireNonNull(selected); }
    }
    public sealed interface ContentResult permits ContentReady, Failure, Cancelled {}
    public record ContentReady(Content content) implements ContentResult {
        public ContentReady { Objects.requireNonNull(content); }
    }
    public sealed interface ComparedVersion permits Buffer, Revision {}
    /** Captured physical text, with its own display identity; never a live document. */
    public record Buffer(List<String> lines, String label) implements ComparedVersion {
        public Buffer {
            lines = List.copyOf(lines); Objects.requireNonNull(label);
            long length = 0;
            for (String line : lines) {
                length += line.length();
                if (line.length() > MAX_LINE) throw new IllegalArgumentException("Current file exceeds the Diff line limit");
            }
            if (lines.size() > MAX_LINES || length > MAX_TEXT)
                throw new IllegalArgumentException("Current file exceeds the Diff text limit");
        }
    }
    public record Revision(EntryRequest entry) implements ComparedVersion {
        public Revision { Objects.requireNonNull(entry); }
    }
    public record CompareRequest(EntryRequest selected, CompareMode mode, ComparedVersion after, boolean reversed) {
        public CompareRequest { Objects.requireNonNull(selected); Objects.requireNonNull(mode); Objects.requireNonNull(after); }
    }
    public record Diff(CompareRequest request, TextComparison text) implements RepositoryDiff {
        public Diff { Objects.requireNonNull(request); Objects.requireNonNull(text); }
        @Override public RepositorySnapshot.Location location() { return request.selected().target().context().location(); }
        @Override public GitPath path() { return request.selected().target().path(); }
        @Override public String label() {
            return request.mode().label() + " · " + request.selected().entry().commit().objectId().substring(0, 7);
        }
        @Override public List<TextComparison.Row> rows() { return text.rows(); }
        @Override public List<Integer> hunks() { return text.hunks(); }
        @Override public boolean detailLimited() { return text.detailLimited(); }
        @Override public String notice() { return text.notice(); }
    }
    public sealed interface PageResult permits PageReady, Failure, Cancelled {}
    public sealed interface DiffResult permits DiffReady, Failure, Cancelled {}
    public record PageReady(Page page) implements PageResult { public PageReady { Objects.requireNonNull(page); } }
    public record DiffReady(Diff diff) implements DiffResult { public DiffReady { Objects.requireNonNull(diff); } }
    public record Failure(RepositoryService.Problem problem, String message) implements PageResult, DiffResult, ContentResult {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements PageResult, DiffResult, ContentResult {}
}
