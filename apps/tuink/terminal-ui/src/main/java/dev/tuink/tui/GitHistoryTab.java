package dev.tuink.tui;

import static dev.tuink.project.git.RepositoryHistory.MAX_COMMITS;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import java.util.*;
import java.util.function.Consumer;

/** Paged history and commit files in the document area, without an editing document. */
final class GitHistoryTab extends GitTextTab {
    private final List<Page> pages = new ArrayList<>();
    private CommitFiles files;
    private List<String> rows = List.of();
    private Map<Integer, CommitRequest> commits = Map.of();
    private Map<Integer, FileRequest> fileRows = Map.of();
    private int moreRow = -1;
    private boolean busy;
    private String error = "";
    private Consumer<PageRequest> more = ignored -> {};
    private Consumer<CommitRequest> choose = ignored -> {};
    private Consumer<FileRequest> diff = ignored -> {};
    private Consumer<VersionRequest> version = ignored -> {};
    private Runnable refresh = () -> {};

    GitHistoryTab(Page first, long generation, Consumer<String> copy) { super(generation, copy); reset(first); }
    void onMore(Consumer<PageRequest> callback) { more = callback; }
    void onCommit(Consumer<CommitRequest> callback) { choose = callback; }
    void onDiff(Consumer<FileRequest> callback) { diff = callback; }
    void onVersion(Consumer<VersionRequest> callback) { version = callback; }
    void onRefresh(Runnable callback) { refresh = callback; }
    Target target() { return pages.getFirst().request().target(); }
    int loaded() { return pages.stream().mapToInt(page -> page.commits().size()).sum(); }
    void busy() { busy = true; error = ""; }
    void cancelled() { busy = false; }
    void failure(String text) { busy = false; error = text; }
    void reset(Page first) { pages.clear(); pages.add(first); files = null; busy = false; error = ""; rebuild(null); }
    void append(Page page) {
        if (!page.request().target().equals(target()) || page.request().offset() != loaded()
            || !page.traversalVersion().equals(pages.getFirst().traversalVersion())) { failure("History page changed; refresh history"); return; }
        pages.add(page); busy = false; error = ""; rebuild(null);
        commits.entrySet().stream().filter(entry -> entry.getValue().page() == page).mapToInt(Map.Entry::getKey).min().ifPresent(this::select);
    }
    void accept(CommitFiles files) { this.files = files; busy = false; error = ""; rebuild(null); }
    private boolean available() {
        if (!contextCurrent) { failure("Repository context changed; reopen history"); return false; }
        return !busy;
    }
    private boolean hasMore() { return pages.getLast().hasMore() && loaded() < MAX_COMMITS; }
    private void loadMore() {
        if (!available() || !hasMore()) return;
        more.accept(new PageRequest(target(), loaded(), Math.min(pages.getFirst().request().size(), MAX_COMMITS - loaded()), pages.getFirst().traversalVersion()));
    }
    private FileRequest selectedFile() {
        return fileRows.get(selectedIndex());
    }
    private void openVersion(boolean before) {
        if (!available()) return; var file = selectedFile(); if (file == null) { failure("Select a changed file first"); return; }
        version.accept(new VersionRequest(file, before || file.change().afterPath() == null ? Side.BEFORE : Side.AFTER));
    }
    @Override boolean canActivate() { return true; }
    @Override boolean doubleClickActivates() { return true; }
    @Override void activate(int index) {
        if (!available()) return;
        if (files != null) { var file = fileRows.get(index); if (file != null) diff.accept(file); }
        else if (index == moreRow) loadMore();
        else { var commit = commits.get(index); if (commit != null) choose.accept(commit); }
    }
    @Override boolean extraInput(TuiInputEvent event) {
        if (files != null && event instanceof TextInput text) {
            if (text.text().equalsIgnoreCase("v")) { openVersion(false); return true; }
            if (text.text().equalsIgnoreCase("b")) { openVersion(true); return true; }
        }
        return false;
    }
    @Override boolean escape() {
        if (files == null) return false;
        String selected = files.request().commit().objectId(); files = null; busy = false; error = ""; rebuild(selected); return true;
    }
    @Override List<Tool> tools() {
        if (files != null) return List.of(new Tool("Back", this::escape), new Tool("Version", () -> openVersion(false)), new Tool("Before", () -> openVersion(true)));
        return hasMore() ? List.of(new Tool("More", this::loadMore), new Tool("Refresh", () -> { if (available()) refresh.run(); }))
            : List.of(new Tool("Refresh", () -> { if (available()) refresh.run(); }));
    }
    private void rebuild(String selected) {
        var rows = new ArrayList<String>(); var commits = new HashMap<Integer, CommitRequest>(); var filesMap = new HashMap<Integer, FileRequest>();
        moreRow = -1;
        if (files == null) {
            rows.add("History: " + target().label()); rows.add("Tip: " + (target().objectId().isEmpty() ? "no commits" : target().objectId()));
            rows.add("Loaded commits: " + loaded() + (pages.getFirst().shallow() ? " · shallow history (local objects only)" : ""));
            for (var page : pages) for (var commit : page.commits()) {
                commits.put(rows.size(), new CommitRequest(page, commit));
                rows.add(commit.objectId().substring(0, 12) + " " + GitPath.display(commit.authoredAt()) + " " + GitPath.display(commit.subject()) + " · " + GitPath.display(commit.author()));
            }
            if (loaded() == 0) rows.add("No commits yet");
            if (hasMore()) { moreRow = rows.size(); rows.add("[Load more commits]"); }
            else if (pages.getLast().hasMore()) rows.add("History list limited to " + MAX_COMMITS + " commits");
        } else {
            rows.add("Commit: " + files.request().commit().objectId());
            rows.add(GitPath.display(files.request().commit().subject()));
            rows.add(GitPath.display(files.request().commit().author()) + " · " + GitPath.display(files.request().commit().authoredAt()));
            rows.add(files.parents().isEmpty() ? "Root commit → empty-tree comparison" : "Parent: " + files.baseObject());
            if (files.parents().size() > 1) rows.add("Merge commit: comparison with first parent of " + files.parents().size());
            if (files.truncated()) rows.add("File list limited");
            for (var change : files.changes()) {
                filesMap.put(rows.size(), new FileRequest(files, change));
                String path = change.beforePath() != null && change.afterPath() != null && !change.beforePath().equals(change.afterPath())
                    ? change.beforePath().label() + " → " + change.afterPath().label() : change.path().label();
                rows.add(change.kind().name().charAt(0) + " " + path);
            }
            if (files.changes().isEmpty()) rows.add("No changed files");
        }
        this.rows = List.copyOf(rows); this.commits = Map.copyOf(commits); fileRows = Map.copyOf(filesMap);
        int first = (files == null ? commits : filesMap).keySet().stream().mapToInt(Integer::intValue).min().orElse(0);
        if (selected != null) first = commits.entrySet().stream().filter(entry -> entry.getValue().commit().objectId().equals(selected)).mapToInt(Map.Entry::getKey).findFirst().orElse(first);
        resetRows(first);
    }
    @Override public String qualifier() { return "History · " + target().label(); }
    @Override int rowCount() { return rows.size(); }
    @Override String rowLabel(int index) { return rows.get(index); }
    @Override String status() {
        if (!error.isEmpty()) return error;
        if (busy) return "Reading Git history…";
        if (!contextCurrent) return "Repository context changed · retained history · reopen to continue";
        if (files != null) return files.label() + " · Enter Diff · V version · B before · Esc history · Ctrl+F Find";
        var commit = commits.get(selectedIndex());
        return (commit == null ? "History · " + target().label() : commit.commit().objectId()) + " · Enter files · Ctrl+F Find loaded commits";
    }
}
