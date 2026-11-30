package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import static dev.tuink.project.git.RepositoryHistory.MAX_REFS;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.widget.WidgetStyleRole;
import java.util.*;
import java.util.function.Consumer;

/** Paged history and commit files in the document area, without an editing document. */
final class GitHistoryTab extends GitTextTab {
    private int maximumCommits = RepositoryHistory.MAX_COMMITS;
    void historyLimit(int value) { maximumCommits = value; }
    private final List<Page> pages = new ArrayList<>();
    private CommitFiles files;
    private GitDiffFiles fileView;
    private List<String> rows = List.of();
    private Map<Integer, CommitRequest> commits = Map.of();
    private Map<Integer, GitHistoryGraph.Line> graphRows = Map.of();
    private int graphWidth, graphColumns;
    private int moreRow = -1;
    private boolean busy;
    private String error = "";
    private Consumer<PageRequest> more = ignored -> {};
    private Consumer<CommitRequest> choose = ignored -> {};
    private Consumer<VersionRequest> version = ignored -> {};
    private Runnable refresh = () -> {};
    private Consumer<Target> changeScope = ignored -> {};

    GitHistoryTab(Page first, long generation, Consumer<String> copy) { super(generation, copy); reset(first); }
    void onMore(Consumer<PageRequest> callback) { more = callback; }
    void onCommit(Consumer<CommitRequest> callback) { choose = callback; }
    void onVersion(Consumer<VersionRequest> callback) { version = callback; }
    void onRefresh(Runnable callback) { refresh = callback; }
    void onScope(Consumer<Target> callback) { changeScope = callback; }
    Target target() { return pages.getFirst().request().target(); }
    CommitRequest selectedCommit() { return files == null ? commits.get(selectedIndex()) : files.request(); }
    int loaded() { return pages.stream().mapToInt(page -> page.commits().size()).sum(); }
    void busy() { busy = true; error = ""; }
    void cancelled() { busy = false; }
    void failure(String text) { busy = false; error = text; }
    void reset(Page first) { if (fileView != null) fileView.closeText(); pages.clear(); pages.add(first); files = null; fileView = null; busy = false; error = ""; rebuild(null); }
    void append(Page page) {
        if (!page.request().target().equals(target()) || page.request().offset() != loaded()
            || !page.traversalVersion().equals(pages.getFirst().traversalVersion())) { failure("History page changed; refresh history"); return; }
        pages.add(page); busy = false; error = ""; rebuild(null);
        commits.entrySet().stream().filter(entry -> entry.getValue().page() == page).mapToInt(Map.Entry::getKey).min().ifPresent(this::select);
    }
    void accept(CommitFiles files) {
        if (fileView != null) fileView.closeText();
        this.files = files; busy = false; error = "";
        var view = GitDiffFiles.commit(files); fileView = view;
        view.mode(diffMode());
        view.onChanged(previous -> adoptDiffRows(view, previous)); rebuild(null);
    }
    private boolean available() {
        if (!contextCurrent) { failure("Repository context changed; reopen history"); return false; }
        return !busy;
    }
    private boolean hasMore() { return pages.getLast().hasMore() && loaded() < maximumCommits; }
    private void loadMore() {
        if (!available() || !hasMore()) return;
        more.accept(new PageRequest(target(), loaded(), Math.min(pages.getFirst().request().size(), maximumCommits - loaded()), pages.getFirst().traversalVersion()));
    }
    private FileRequest selectedFile() {
        return fileView != null && fileView.input(selectedIndex()) instanceof GitDiffFiles.Commit commit ? commit.request() : null;
    }
    private void openVersion(boolean before) {
        if (!available()) return; var file = selectedFile(); if (file == null) { failure("Select a changed file first"); return; }
        version.accept(new VersionRequest(file, before || file.change().afterPath() == null ? Side.BEFORE : Side.AFTER));
    }
    private void toggleScope() {
        if (available()) changeScope.accept(target().withScope(target().scope() == Scope.SELECTED ? Scope.ALL_BRANCHES : Scope.SELECTED));
    }
    @Override boolean canActivate() { return true; }
    @Override boolean doubleClickActivates() { return true; }
    @Override void activate(int index) {
        if (files != null) { fileView.toggle(index, contextCurrent); return; }
        if (!available()) return;
        if (index == moreRow) loadMore();
        else { var commit = commits.get(index); if (commit != null) choose.accept(commit); }
    }
    @Override boolean extraInput(TuiInputEvent event) {
        if (diffInput(event)) return true;
        if (files == null && event instanceof TextInput text && text.text().equalsIgnoreCase("a")) { toggleScope(); return true; }
        if (files != null && event instanceof TextInput text) {
            if (text.text().equalsIgnoreCase("v")) { openVersion(false); return true; }
            if (text.text().equalsIgnoreCase("b")) { openVersion(true); return true; }
        }
        return false;
    }
    @Override boolean escape() {
        if (clearTextSelection()) return true;
        if (files == null) return false;
        if (fileView.collapse(selectedIndex())) return true;
        String selected = files.request().commit().objectId(); fileView.closeText(); files = null; fileView = null; busy = false; error = ""; rebuild(selected); return true;
    }
    @Override List<Tool> tools() {
        if (files != null) return List.of(new Tool("Back", this::escape), new Tool("Version", () -> openVersion(false)), new Tool("Before", () -> openVersion(true)));
        var tools = new ArrayList<Tool>();
        if (hasMore()) tools.add(new Tool("More", this::loadMore));
        tools.add(new Tool("Refresh", () -> { if (available()) refresh.run(); }));
        tools.add(new Tool(target().scope() == Scope.ALL_BRANCHES ? "Selected" : "All branches", this::toggleScope));
        return List.copyOf(tools);
    }
    private UiSymbols rowSymbols;
    private void rebuild(String selected) {
        rowSymbols = UiSymbols.current();
        if (fileView != null) { graphRows = Map.of(); graphWidth = graphColumns = 0; resetRows(fileView.firstFile()); return; }
        var rows = new ArrayList<String>(); var commits = new HashMap<Integer, CommitRequest>();
        var graphRows = new HashMap<Integer, GitHistoryGraph.Line>(); graphWidth = 0;
        moreRow = -1;
        if (files == null) {
            rows.add("History: " + target().label());
            if(target().filters().active())rows.add(target().filters().summary());
            if(pages.stream().anyMatch(Page::filterLimited))rows.add(UiSymbols.drawing("Filtered scan limited · increase history limit or narrow the query"));
            rows.add(target().scope() == Scope.ALL_BRANCHES ? "Roots: " + target().roots().size()
                : "Tip: " + (target().objectId().isEmpty() ? "no commits" : target().objectId()));
            rows.add("Loaded commits: " + loaded() + (pages.getFirst().shallow() ? UiSymbols.drawing(" · shallow history (local objects only)") : ""));
            var ordered = new ArrayList<CommitRequest>();
            for (var page : pages) for (var commit : page.commits()) ordered.add(new CommitRequest(page, commit));
            var graph = GitHistoryGraph.layout(ordered.stream().map(CommitRequest::commit).toList()); graphWidth = graph.width();
            if (graph.limited()) rows.add("Graph limited to " + GitHistoryGraph.MAX_LANES + UiSymbols.drawing(" lanes · select a branch"));
            if (target().refsTruncated()) rows.add("Branch labels/roots limited to " + MAX_REFS);
            var labels = refLabels();
            for (var line : graph.lines()) {
                graphRows.put(rows.size(), line);
                if (line.connector()) rows.add("");
                else {
                    var request = ordered.get(line.commitIndex()); var commit = request.commit();
                    commits.put(rows.size(), request);
                    var names = labels.getOrDefault(commit.objectId(), List.of());
                    String badges = names.isEmpty() ? "" : String.join(" ", names.subList(0, Math.min(4, names.size())))
                        + (names.size() > 4 ? " [" + (names.size() - 4) + " more refs]" : "") + " ";
                    rows.add(commit.objectId().substring(0, 12) + " " + badges + GitPath.display(commit.subject())
                        + UiSymbols.drawing(" · ") + GitPath.display(commit.author()) + UiSymbols.drawing(" · ") + GitPath.display(commit.authoredAt())
                        + (commit.shallowBoundary() ? UiSymbols.drawing(" · shallow boundary") : ""));
                }
            }
            if (loaded() == 0) rows.add("No commits yet");
            if (hasMore()) {
                moreRow = rows.size(); graphRows.put(moreRow, graph.continuation()); rows.add("[Load more commits]");
            }
            else if (pages.getLast().hasMore()) rows.add("History list limited to " + maximumCommits + " commits");
        }
        this.rows = List.copyOf(rows); this.commits = Map.copyOf(commits); this.graphRows = Map.copyOf(graphRows);
        if (graphColumns == 0 && graphWidth > 0) graphColumns = graphWidth;
        int first = commits.keySet().stream().mapToInt(Integer::intValue).min().orElse(0);
        if (selected != null) first = commits.entrySet().stream().filter(entry -> entry.getValue().commit().objectId().equals(selected)).mapToInt(Map.Entry::getKey).findFirst().orElse(first);
        resetRows(first);
    }
    private Map<String, List<String>> refLabels() {
        var labels = new HashMap<String, List<String>>(); var head = target().context().head();
        if (!head.objectId().isEmpty()) labels.computeIfAbsent(head.objectId(), ignored -> new ArrayList<>()).add(
            head.kind() == RepositorySnapshot.HeadKind.BRANCH ? UiSymbols.drawing("[HEAD → ") + GitPath.display(head.name()) + "]" : "[HEAD detached]");
        var refs = new ArrayList<>(target().refs());
        if (target().branch() != null && refs.stream().noneMatch(ref -> ref.fullName().equals(target().branch().fullName()))) refs.add(target().branch());
        for (var ref : refs) {
            if (head.kind() == RepositorySnapshot.HeadKind.BRANCH && ref.fullName().equals("refs/heads/" + head.name()) && ref.objectId().equals(head.objectId())) continue;
            labels.computeIfAbsent(ref.objectId(), ignored -> new ArrayList<>()).add("["
                + (ref.scope() == RepositoryBranches.Scope.REMOTE ? "remote: " : "") + GitPath.display(ref.name()) + "]");
        }
        for (var tag : target().tags()) labels.computeIfAbsent(tag.commitObjectId(), ignored -> new ArrayList<>()).add("[tag: " + GitPath.display(tag.name()) + "]");
        return labels;
    }
    private String graphPrefix(GitHistoryGraph.Line line) {
        if (graphColumns == 0) return "";
        String text = line.displayText();
        if (text.length() > graphColumns && !text.substring(graphColumns).isBlank())
            return text.substring(0, Math.max(0, graphColumns - 1)) + UiSymbols.cell('…');
        return text.substring(0, Math.min(text.length(), graphColumns)) + " ".repeat(Math.max(0, graphColumns - text.length()));
    }
    @Override void prepareWidth(int width) {
        if (fileView != null) fileView.width(width);
        else {
            if (rowSymbols != UiSymbols.current()) {
                var selected = commits.get(selectedIndex());
                rebuild(selected == null ? null : selected.commit().objectId());
            }
            graphColumns = graphRows.isEmpty() ? 0 : Math.min(graphWidth, Math.max(0, width / 3));
        }
    }
    @Override GitDiffFiles diffFiles() { return fileView; }
    @Override WidgetStyleRole rowStyle(int index) { return fileView == null ? null : fileView.row(index).style(); }
    @Override boolean singleClickActivates(int index, PointerEvent event, Rect content) {
        return fileView != null && fileView.row(index).kind() == GitDiffFiles.Kind.FILE && event.column() >= content.x() && event.column() < content.x() + 2;
    }
    @Override void nextHunk(boolean reverse) { diffHunk(reverse); }
    @Override boolean selectableRow(int index) {
        if (fileView != null) return fileView.selectable(index);
        return index == moreRow || !graphRows.containsKey(index) || !graphRows.get(index).connector();
    }
    @Override String copyRow(int index) { return fileView == null ? rows.get(index) : fileView.text(index); }
    @Override String searchRow(int index) { return fileView == null ? copyRow(index) : super.searchRow(index); }
    @Override boolean listSearchRow(int index) { return fileView == null ? selectableRow(index) : super.listSearchRow(index); }
    @Override String copyAll() {
        if (fileView != null) return fileView.copyAll();
        return String.join("\n", java.util.stream.IntStream.range(0, rowCount()).filter(this::selectableRow).mapToObj(this::copyRow).toList());
    }
    @Override List<DecorationCell> rowDecorations(int index) {
        if (fileView != null) return fileView.decorations(index);
        var line = graphRows.get(index); if (line == null) return List.of();
        String prefix = graphPrefix(line); var cells = new ArrayList<DecorationCell>();
        for (int column = 0; column < prefix.length(); column++) {
            if (prefix.charAt(column) == ' ') continue;
            int lane = column < line.colors().size() ? line.colors().get(column) : 0;
            cells.add(new DecorationCell(column, String.valueOf(prefix.charAt(column)),
                GitGraphStyles.LANES.get(Math.floorMod(lane, GitGraphStyles.LANES.size()))));
        }
        return List.copyOf(cells);
    }
    @Override public String qualifier() { return files == null ? UiSymbols.drawing("History · ") + target().label() : UiSymbols.drawing("Diff · ") + files.label(); }
    @Override public java.nio.file.Path captionPath() {
        var input = fileView == null ? null : fileView.input(selectedIndex());
        return input == null ? null : GitPaths.resolveIfSupported(java.nio.file.Path.of(java.net.URI.create(target().context().location().workTree())),input.path()).orElse(null);
    }
    @Override int rowCount() { return fileView == null ? rows.size() : fileView.size(); }
    @Override String rowLabel(int index) {
        if (fileView != null) return fileView.text(index);
        var graph = graphRows.get(index);
        return graph == null || graphColumns == 0 ? rows.get(index) : graphPrefix(graph) + (rows.get(index).isEmpty() ? "" : " " + rows.get(index));
    }
    @Override String status() {
        if (!error.isEmpty()) return error;
        if (busy) return UiSymbols.drawing("Reading Git history…");
        if (!contextCurrent) return UiSymbols.drawing("Repository context changed · retained history · reopen to continue");
        if (files != null) return files.label() + UiSymbols.drawing(" · ") + positionStatus() + UiSymbols.drawing(" · ") + fileView.status(selectedIndex()) + UiSymbols.drawing(" · V version · B before · Esc collapse/history · Shift+arrows select · Ctrl+C copy · Ctrl+F Find");
        var commit = commits.get(selectedIndex());
        return (commit == null ? UiSymbols.drawing("History · ") + target().label() : commit.commit().objectId()) + UiSymbols.drawing(" · ") + positionStatus() + UiSymbols.drawing(" · Enter files · A all/selected · Ctrl+F Find loaded commits");
    }
}
