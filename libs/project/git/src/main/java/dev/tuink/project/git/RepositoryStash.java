package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;
import java.util.List;
import java.util.Objects;

/** Saved Git objects and pinned reflog entries; editor buffers are never stash contents. */
public final class RepositoryStash {
    private RepositoryStash() {}
    public enum Action { CREATE, APPLY, APPLY_DROP, DROP, BRANCH }
    public enum Part {
        INDEX("Index"), WORKTREE("Working tree"), UNTRACKED("Untracked");
        private final String label;
        Part(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Entry(String selector, String objectId, long timestamp, String message, String branch) {
        public Entry { Objects.requireNonNull(selector); Objects.requireNonNull(objectId); Objects.requireNonNull(message); Objects.requireNonNull(branch); }
    }
    public record Catalog(RepositorySnapshot snapshot, List<Entry> entries, String version, boolean truncated) {
        public Catalog { entries = List.copyOf(entries); }
        public Entry selected(String selector) { return entries.stream().filter(e -> e.selector().equals(selector)).findFirst().orElse(null); }
    }
    public record Section(Part part, String before, String after, List<RepositoryBranches.Change> changes, boolean truncated) {
        public Section { changes = List.copyOf(changes); }
    }
    public record View(Catalog catalog, Entry entry, String base, String index, String untracked, List<Section> sections) {
        public View { sections = List.copyOf(sections); }
    }
    public record FileRequest(View view, Section section, RepositoryBranches.Change change) {
        public FileRequest { if (!view.sections().contains(section) || !section.changes().contains(change)) throw new IllegalArgumentException("File is outside this stash section"); }
    }
    public record FileDiff(FileRequest request, TextComparison text) implements RepositoryDiff {
        public RepositorySnapshot.Location location() { return request.view().catalog().snapshot().location(); }
        public GitPath path() { return request.change().path(); }
        public String label() { return request.view().entry().selector() + " · " + request.section().part().label(); }
        public List<TextComparison.Row> rows() { return text.rows(); }
        public List<Integer> hunks() { return text.hunks(); }
        public boolean detailLimited() { return text.detailLimited(); }
        public String notice() { return text.notice(); }
    }
    /** allSaved includes current saved changes; paths adds captured candidates or defines an explicit scope. */
    public record Selection(Catalog catalog, Entry entry, Action action, String message, List<GitPath> paths,
                            boolean includeUntracked, boolean keepIndex, boolean restoreIndex, String branch, boolean allSaved) {
        public Selection(Catalog catalog,Entry entry,Action action,String message,List<GitPath> paths,
                         boolean includeUntracked,boolean keepIndex,boolean restoreIndex,String branch) {
            this(catalog,entry,action,message,paths,includeUntracked,keepIndex,restoreIndex,branch,action==Action.CREATE&&paths.isEmpty());
        }
        public Selection { Objects.requireNonNull(catalog); Objects.requireNonNull(action); Objects.requireNonNull(message); paths = List.copyOf(paths); Objects.requireNonNull(branch); }
    }
    public record Plan(Selection selection, String baseObject, List<GitPath> paths, List<GitPath> verificationPaths,
                       String indexManifest, String indexFlagsManifest, String workingVersion, String operationVersion,
                       String outsideWorkingVersion, RepositoryWrite.Preparation preparation) implements RepositoryWrite.Request {
        public Plan(Selection selection, String baseObject, List<GitPath> paths, List<GitPath> verificationPaths,
                    String indexManifest, String indexFlagsManifest, String workingVersion, String operationVersion, String outsideWorkingVersion) {
            this(selection,baseObject,paths,verificationPaths,indexManifest,indexFlagsManifest,workingVersion,operationVersion,outsideWorkingVersion,null);
        }
        public Plan { paths = List.copyOf(paths); verificationPaths = List.copyOf(verificationPaths); }
        public RepositorySnapshot.Location location() { return selection.catalog().snapshot().location(); }
        public RepositorySnapshot.Head head() { return selection.catalog().snapshot().head(); }
        public Action action() { return selection.action(); }
        public String label() { return switch (action()) {
            case CREATE -> "Create stash"; case APPLY -> "Apply stash"; case APPLY_DROP -> "Apply and drop stash";
            case DROP -> "Drop stash"; case BRANCH -> "Create branch from stash";
        }; }
        public String target() { return selection.entry() == null ? paths.size() + " saved path(s)" : selection.entry().selector() + " @" + selection.entry().objectId().substring(0, 12); }
        public boolean changesFiles() { return action() != Action.DROP; }
    }
    public sealed interface CatalogResult permits CatalogReady, Failure {}
    public sealed interface ViewResult permits ViewReady, Failure {}
    public sealed interface FileResult permits FileReady, Failure {}
    public sealed interface PlanResult permits PlanReady, Failure {}
    public record CatalogReady(Catalog catalog) implements CatalogResult {}
    public record ViewReady(View view) implements ViewResult {}
    public record FileReady(FileDiff diff) implements FileResult {}
    public record PlanReady(Plan plan) implements PlanResult {}
    public record Failure(RepositoryService.Problem problem, String message) implements CatalogResult, ViewResult, FileResult, PlanResult {}
}
