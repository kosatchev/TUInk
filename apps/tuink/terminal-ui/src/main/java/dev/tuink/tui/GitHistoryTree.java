package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import static dev.tuink.project.git.RepositoryHistory.MAX_REFS;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryBranches.Catalog;
import dev.tuink.project.git.RepositoryBranches.Ref;
import dev.tuink.project.git.RepositoryBranches.Tag;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.project.git.RepositoryHistory.*;
import java.util.*;

/** Window-local navigation and immutable history pages. No repository reads occur here. */
final class GitHistoryTree {
    private int maximumCommits = RepositoryHistory.MAX_COMMITS;
    void historyLimit(int value) { maximumCommits = value; }
    enum Group {
        LOCAL("Local"), REMOTE("Remote"), TAGS("Tags");
        final String label;
        Group(String label) { this.label = label; }
        String key() { return "group:" + name(); }
    }
    enum Kind { GROUP, SOURCE, SEPARATOR, COMMIT, METADATA, CONNECTOR, MORE, MESSAGE }
    record Source(Group group, String fullName) {
        String key() { return group.name() + ":" + fullName; }
        boolean all() { return fullName.isEmpty(); }
    }
    record Row(Kind kind, String key, String text, String suffix, Group group, Source source,
        CommitRequest commit, GitHistoryGraph.Line ink) {
        boolean selectable() { return kind == Kind.GROUP || kind == Kind.SOURCE || kind == Kind.COMMIT || kind == Kind.MORE; }
    }
    private record Bookmark(String selection, int scrollFromSelection, int loaded) {}
    private record Cached(Target target, List<Page> pages) { int count() { return pages.stream().mapToInt(p -> p.commits().size()).sum(); } }
    private final EnumSet<Group> expanded = EnumSet.of(Group.LOCAL);
    private final Map<Source, Bookmark> bookmarks = new HashMap<>();
    private final LinkedHashMap<Source, Cached> cache = new LinkedHashMap<>();
    private Catalog catalog;
    private Source active;
    private List<Page> pages = List.of();
    private List<Row> rows = List.of();
    private UiSymbols rowSymbols;
    private String selected = "", query = "", error = "";
    private int firstVisible;
    private long historyEpoch;
    private PageRequest requested;
    private boolean reading, openSelection;
    private Bookmark resume;
    private Order order = Order.TOPOLOGICAL;

    void clear() {
        remember(); catalog = null; active = null; pages = List.of(); rows = List.of(); bookmarks.clear(); cache.clear();
        selected = query = error = ""; firstVisible = 0; requested = null; reading = false; openSelection = false; resume = null; historyEpoch++;
    }
    List<Row> rows() {
        if (rowSymbols != UiSymbols.current()) rebuild();
        return rows;
    }
    Catalog catalog() { return catalog; }
    Source active() { return active; }
    long historyEpoch() { return historyEpoch; }
    Order order() { return order; }
    String error() { return error; }
    boolean reading() { return reading || requested != null; }
    int loaded() { return pages.stream().mapToInt(p -> p.commits().size()).sum(); }
    int firstVisible() { return firstVisible; }
    int selectedIndex() {
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).key().equals(selected)) return i;
        return rows.isEmpty() ? -1 : 0;
    }
    Row selectedRow() { int index = selectedIndex(); return index < 0 ? null : rows.get(index); }
    void position(int index, int first) {
        rememberPosition();
        if (index >= 0 && index < rows.size()) {
            if (!rows.get(index).key().equals(selected)) resume = null;
            selected = rows.get(index).key();
        }
        firstVisible = Math.max(0, first);
        rememberPosition();
    }
    private RepositoryHistory.Filters historyFilters=RepositoryHistory.Filters.NONE;
    RepositoryHistory.Filters historyFilters(){return historyFilters;}
    void historyFilters(RepositoryHistory.Filters value){if(!historyFilters.equals(value)){historyFilters=value;refresh();if(active!=null)start(active);rebuild();}}
    void refresh() { remember(); cache.clear(); pages = List.of(); requested = null; reading = false; error = ""; historyEpoch++; rebuild(); }
    void accept(Catalog value) {
        boolean initial = selected.isEmpty();
        boolean awaitingMatch = !query.isEmpty() && rows.stream().noneMatch(row -> row.selectable() && row.kind() != Kind.GROUP && matches(row));
        remember(); boolean same = Objects.equals(catalog, value);
        catalog = value; if (!same) cache.clear();
        if (active != null && target(active) == null) { active = null; pages = List.of(); }
        if (active != null) start(active);
        rebuild();
        if (initial) { if (query.isEmpty()) selectCurrent(); else filter(query); }
        else if (!same && awaitingMatch) filter(query);
        if (openSelection) { openSelection = false; openSelected(); }
    }
    void showSelection() { if (catalog == null) openSelection = true; else openSelected(); }
    private void openSelected() {
        Row row = selectedRow();
        Source source = row != null && row.source() != null ? row.source() : currentSource();
        if (source != null && !source.equals(active)) open(source);
    }
    private Source currentSource() {
        if (catalog == null) return null;
        var head = catalog.request().head();
        return catalog.refs().stream().filter(ref -> ref.fullName().equals("refs/heads/" + head.name()))
            .map(ref -> new Source(Group.LOCAL, ref.fullName())).findFirst().orElse(new Source(Group.LOCAL, "HEAD"));
    }
    private void selectCurrent() {
        Source current = currentSource();
        if (current != null) { selected = current.key(); expanded.add(current.group()); rebuild(); }
    }
    void toggle(Group group) {
        rememberPosition();
        if (expanded.remove(group)) {
            if (active != null && active.group() == group) collapse();
        } else expanded.add(group);
        selected = group.key(); rebuild();
    }
    boolean expanded(Group group) { return expanded.contains(group); }
    void open(Source source) {
        if (source.equals(active)) { collapse(); return; }
        remember(); active = source; expanded.add(source.group()); selected = source.key(); firstVisible = 0;
        start(source); rebuild();
    }
    private void start(Source source) {
        historyEpoch++; error = ""; reading = false; requested = null; resume = bookmarks.get(source);
        Target target = target(source);
        Cached saved = cache.remove(source);
        if (saved != null && saved.target().equals(target)) {
            pages = saved.pages(); rebuild(); restore(); resume = null; return;
        }
        pages = List.of();
        if (target != null) requested = PageRequest.first(target);
    }
    void collapse() {
        remember(); if (active != null) selected = active.key();
        active = null; pages = List.of(); requested = null; reading = false; resume = null; error = ""; historyEpoch++; rebuild();
    }
    private void remember() {
        if (active == null || pages.isEmpty()) return;
        rememberPosition();
        var previous = bookmarks.get(active);
        bookmarks.put(active, previous == null ? new Bookmark(active.key(), 0, loaded())
            : new Bookmark(previous.selection(), previous.scrollFromSelection(), loaded()));
        cache.remove(active); cache.put(active, new Cached(pages.getFirst().request().target(), pages));
        trimCache(0);
    }
    private void rememberPosition() {
        if (active == null || pages.isEmpty() || resume != null && !selected.equals(resume.selection())) return;
        var row = selectedRow();
        if (row == null || !active.equals(row.source())) return;
        var previous = bookmarks.get(active);
        if (row.kind() == Kind.COMMIT || row.kind() == Kind.MORE || previous == null || previous.selection().equals(active.key()))
            bookmarks.put(active, new Bookmark(selected, firstVisible - selectedIndex(), loaded()));
    }
    private void trimCache(int activeCount) {
        while (!cache.isEmpty() && (cache.size() > 4 || cache.values().stream().mapToInt(Cached::count).sum() + activeCount > maximumCommits))
            cache.remove(cache.keySet().iterator().next());
    }
    Target target() { return active == null ? null : target(active); }
    private Target target(Source source) {
        if (catalog == null) return null;
        Ref ref = null; Tag tag = null;
        if (!source.all() && !source.fullName().equals("HEAD")) {
            if (source.group() == Group.TAGS) tag = catalog.tags().stream().filter(value -> value.fullName().equals(source.fullName())).findFirst().orElse(null);
            else ref = catalog.refs().stream().filter(value -> value.fullName().equals(source.fullName())).findFirst().orElse(null);
            if (ref == null && tag == null) return null;
        }
        Scope scope = source.all() ? source.group() == Group.LOCAL ? Scope.LOCAL_BRANCHES : Scope.REMOTE_BRANCHES : Scope.SELECTED;
        return Target.captured(catalog, ref, tag, scope, order).withFilters(historyFilters);
    }
    Ref selectedBranch() {
        Row row = selectedRow(); Source source = row == null ? null : row.source();
        Target target = source == null ? null : target(source); return target == null ? null : target.branch();
    }
    Target selectedTarget() {
        Row row = selectedRow(); Source source = row != null && row.source() != null ? row.source() : active;
        return source == null ? null : target(source);
    }
    void toggleOrder() {
        remember(); order = order == Order.TOPOLOGICAL ? Order.CHRONOLOGICAL : Order.TOPOLOGICAL;
        cache.clear(); if (active != null) start(active); rebuild();
    }
    PageRequest takeRequest() { PageRequest value = requested; requested = null; reading = value != null; return value; }
    boolean requestReady() { return requested != null; }
    void accept(Page page) {
        if (active == null || !page.request().target().equals(target()) || page.request().offset() != loaded()) return;
        reading = false;
        var next = new ArrayList<>(pages); next.add(page); pages = List.copyOf(next); trimCache(loaded());
        error = ""; rebuild(); restore();
        if (resume != null && moreAvailable() && (loaded() < resume.loaded()
            || rows.stream().noneMatch(row -> row.key().equals(resume.selection())))) more();
        else resume = null;
    }
    private void restore() {
        if (resume == null) return;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).key().equals(resume.selection())) {
            selected = resume.selection(); firstVisible = Math.max(0, i + resume.scrollFromSelection()); return;
        }
    }
    boolean moreAvailable() { return !pages.isEmpty() && pages.getLast().hasMore() && loaded() < maximumCommits; }
    void more() {
        if (reading() || !moreAvailable()) return;
        requested = new PageRequest(target(), loaded(), Math.min(100, maximumCommits - loaded()), pages.getLast().traversalVersion()); rebuild();
    }
    void failure(String text) { reading = false; requested = null; error = text; resume = null; rebuild(); }
    void cancelled() { reading = false; requested = null; rebuild(); }
    void filter(String text) {
        rememberPosition(); query = text.toLowerCase(Locale.ROOT); resume = null;
        if (catalog != null && !query.isEmpty()) {
            for (var ref : catalog.refs()) if (ref.name().toLowerCase(Locale.ROOT).contains(query))
                expanded.add(ref.scope() == RepositoryBranches.Scope.LOCAL ? Group.LOCAL : Group.REMOTE);
            if (catalog.tags().stream().anyMatch(tag -> tag.name().toLowerCase(Locale.ROOT).contains(query))) expanded.add(Group.TAGS);
        }
        rebuild();
        if (query.isEmpty()) return;
        for (Row row : rows) if (row.selectable() && row.kind() != Kind.GROUP && matches(row)) { selected = row.key(); firstVisible = Math.max(0, selectedIndex() - 2); break; }
    }
    private boolean matches(Row row) {
        String value = row.text() + " " + row.suffix();
        if (row.commit() != null) value += " " + row.commit().commit().author() + " " + row.commit().commit().objectId();
        return value.toLowerCase(Locale.ROOT).contains(query);
    }
    private boolean show(Source source, String name) {
        return query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)
            || source.equals(active) && pages.stream().flatMap(page -> page.commits().stream())
                .anyMatch(commit -> (commit.subject() + " " + commit.author() + " " + commit.objectId()).toLowerCase(Locale.ROOT).contains(query));
    }
    private void rebuild() {
        rowSymbols = UiSymbols.current();
        if (catalog == null) { rows = List.of(); return; }
        var result = new ArrayList<Row>();
        if(historyFilters.active())result.add(new Row(Kind.MESSAGE,"history-filter",historyFilters.summary(),"",null,null,null,null));
        for (Group group : Group.values()) {
            result.add(new Row(Kind.GROUP, group.key(), group.label, "", group, null, null, null));
            if (!expanded.contains(group)) continue;
            if (group != Group.TAGS) {
                var all = new Source(group, "");
                if (query.isEmpty() || all.equals(active) && show(all, "")) sourceRow(result, all, "All");
                result.add(new Row(Kind.SEPARATOR, group.key() + ":separator", UiSymbols.label("────────────────────────"), "", group, null, null, null));
                var current = currentSource();
                if (group == Group.LOCAL && current != null && current.fullName().equals("HEAD") && show(current, catalog.request().head().label()))
                    sourceRow(result, current, GitPath.display(catalog.request().head().label()) + UiSymbols.label(" ★"));
                var refs = catalog.refs().stream().filter(ref -> (ref.scope() == RepositoryBranches.Scope.LOCAL) == (group == Group.LOCAL))
                    .sorted(Comparator.comparing((Ref ref) -> !ref.fullName().equals("refs/heads/" + catalog.request().head().name())).thenComparing(Ref::name)).toList();
                for (var ref : refs) {
                    var source = new Source(group, ref.fullName());
                    if (show(source, ref.name())) sourceRow(result, source, GitPath.display(ref.name())
                        + (ref.fullName().equals("refs/heads/" + catalog.request().head().name()) ? UiSymbols.label(" ★") : ""));
                }
            } else for (var tag : catalog.tags()) {
                var source = new Source(group, tag.fullName());
                if (show(source, tag.name())) sourceRow(result, source, GitPath.display(tag.name()));
            }
        }
        if (catalog.truncated()) message(result, "Reference list limited");
        if (catalog.omittedNonCommitRefs() > 0) message(result, "Non-commit refs omitted: " + catalog.omittedNonCommitRefs());
        if (!query.isEmpty() && result.stream().noneMatch(row -> row.kind() == Kind.SOURCE)) message(result, "No matching branches or tags");
        rows = List.copyOf(result);
        if (rows.stream().noneMatch(row -> row.key().equals(selected))) {
            selected = active != null && rows.stream().anyMatch(row -> row.key().equals(active.key())) ? active.key() : rows.getFirst().key();
        }
    }
    private void sourceRow(ArrayList<Row> result, Source source, String label) {
        result.add(new Row(Kind.SOURCE, source.key(), label, "", source.group(), source, null, null));
        if (!source.equals(active)) return;
        if (!error.isEmpty()) message(result, error);
        if (pages.isEmpty()) { message(result, reading() ? UiSymbols.label("Reading commits…") : "No commits"); return; }
        var commits = new ArrayList<CommitRequest>();
        for (var page : pages) for (var commit : page.commits()) commits.add(new CommitRequest(page, commit));
        var graph = GitHistoryGraph.layout(commits.stream().map(CommitRequest::commit).toList());
        var captured = pages.getFirst().request().target();
        if(pages.stream().anyMatch(Page::filterLimited))message(result,UiSymbols.label("Filtered scan limited · narrow the query"));
        if (graph.limited()) message(result, "Graph limited to " + GitHistoryGraph.MAX_LANES + " lanes");
        if (target().refsTruncated()) message(result, "History references limited to " + MAX_REFS);
        if (pages.getFirst().shallow()) message(result, UiSymbols.label("Shallow history · ◇ boundary"));
        for (var line : graph.lines()) {
            if (line.connector()) {
                result.add(new Row(Kind.CONNECTOR, source.key() + ":line:" + result.size(), "", "", source.group(), source, null,
                    GitHistoryGraph.leftGrowing(line, graph.width(), 6))); continue;
            }
            var request = commits.get(line.commitIndex()); var commit = request.commit();
            String key = source.key() + "@" + commit.objectId();
            var names = new LinkedHashSet<String>();
            for (var tag : captured.tags()) if (tag.commitObjectId().equals(commit.objectId())) names.add(tag.name());
            if (captured.tag() != null && captured.tag().commitObjectId().equals(commit.objectId())) names.add(captured.tag().name());
            var tags = List.copyOf(names);
            String suffix = tags.isEmpty() ? "" : "[" + GitPath.display(tags.getFirst()) + (tags.size() > 1 ? " +" + (tags.size() - 1) : "") + "]";
            result.add(new Row(Kind.COMMIT, key, GitPath.display(commit.subject()), suffix, source.group(), source, request,
                GitHistoryGraph.leftGrowing(line, graph.width(), 6)));
            result.add(new Row(Kind.METADATA, key + ":meta", GitPath.display(commit.author()) + UiSymbols.label(" · ") + commit.objectId().substring(0, 7), "",
                source.group(), source, request, GitHistoryGraph.leftGrowing(GitHistoryGraph.metadata(line, commit), graph.width(), 6)));
        }
        if (commits.isEmpty()) message(result, "No commits");
        if (moreAvailable()) result.add(new Row(Kind.MORE, source.key() + ":more", reading() ? UiSymbols.label("Reading commits…") : "[More commits]", "",
            source.group(), source, null, GitHistoryGraph.leftGrowing(graph.continuation(), graph.width(), 6)));
        else if (pages.getLast().hasMore()) message(result, "History limited to " + maximumCommits + " commits");
    }
    private void message(ArrayList<Row> rows, String text) {
        rows.add(new Row(Kind.MESSAGE, "message:" + rows.size(), "    " + text, "", active == null ? null : active.group(), active, null, null));
    }
}
