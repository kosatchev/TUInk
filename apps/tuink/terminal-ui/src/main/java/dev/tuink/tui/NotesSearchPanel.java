package dev.tuink.tui;

import dev.tuink.workbench.notes.NotesSearchController;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.widget.*;
import dev.tuink.notes.NotesSearch;
import dev.tuink.project.search.ProjectSearch;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Notes data/Scope adapter over the same controls, state, renderer and input as Files. */
final class NotesSearchPanel extends ProjectSearchPanel {
    enum Kind { NONE, CHANGED, REQUEST, STOP, SCOPE, OPEN_HIT }
    record Action(Kind kind, dev.tuink.notes.NoteGroups.Scope scope, NotesSearch.Hit hit, long generation, Set<dev.tuink.notes.NoteGroups.Scope> scopes) {
        Action { scopes = Set.copyOf(scopes); }
        Action(Kind kind, dev.tuink.notes.NoteGroups.Scope scope, NotesSearch.Hit hit, long generation) {
            this(kind, scope, hit, generation, scope == null ? Set.of() : Set.of(scope));
        }
    }
    record Row(String text, String group, NotesSearch.Hit hit, int prefixLength) {}
    private dev.tuink.notes.NoteGroups.Scope noteScope = dev.tuink.notes.NoteGroups.Scope.all();
    private List<String> tags = List.of();
    private MultiSelectDropDown<dev.tuink.notes.NoteGroups.Scope> scopes;
    private Map<String, String> titles = Map.of();
    private List<NotesSearch.Hit> adoptedHits = List.of();
    private List<NotesSearch.Issue> adoptedIssues = List.of();
    private Map<ProjectSearch.Match, NotesSearch.Hit> originalHits = Map.of();

    NotesSearchPanel() { rebuildScopes(); }
    TextField query() { return query; }
    boolean caseSensitive() { return caseSensitive; }
    @Override boolean notes() { return true; }
    @Override MultiSelectDropDown<dev.tuink.notes.NoteGroups.Scope> scopeControl() { return scopes; }
    @Override String groupTitle(Group group) { return titles.getOrDefault(group.target.key(), group.target.label()); }
    dev.tuink.notes.NoteGroups.Scope scope() { return noteScope; }
    void scope(dev.tuink.notes.NoteGroups.Scope scope) {
        this.noteScope = Objects.requireNonNull(scope);
        selectScopes(Set.of(scope));
    }
    Set<dev.tuink.notes.NoteGroups.Scope> selectedScopes() { return scopes.selectedValues(); }
    void selectScopes(Set<dev.tuink.notes.NoteGroups.Scope> values) {
        var next = Set.copyOf(values);
        if (next.equals(selectedScopes())) return;
        rebuildScopes(next);
        if (!next.isEmpty() && !next.contains(noteScope)) noteScope = scopes.options().stream()
            .map(MultiSelectDropDown.Option::value).filter(next::contains).findFirst().orElseThrow();
    }
    void scopes(List<String> fullTagPaths) {
        var paths = new java.util.TreeSet<String>();
        for (String tag : fullTagPaths) {
            String[] segments = tag.split("/", -1);
            if (java.util.Arrays.stream(segments).anyMatch(String::isBlank)) continue;
            String path = "";
            for (String segment : segments) { path = path.isEmpty() ? segment : path + "/" + segment; paths.add(path); }
        }
        List<String> values = List.copyOf(paths);
        if (tags.equals(values)) return;
        tags = values; rebuildScopes();
    }
    void titles(Map<String, String> titles) {
        Map<String, String> next = Map.copyOf(titles);
        if (this.titles.equals(next)) return;
        this.titles = next; rebuild();
    }
    void update(NotesSearchController.State state) {
        Objects.requireNonNull(state);
        boolean changed = !state.hits().equals(adoptedHits) || !state.issues().equals(adoptedIssues);
        if (!query.text().equals(state.query())) query.set(state.query());
        var options = state.options();
        caseSensitive = !options.caseInsensitive(); mode = options.matchMode(); wholeWord = options.wholeWord();
        if (changed) {
            groups.clear(); issues.clear();
            var originals = new IdentityHashMap<ProjectSearch.Match, NotesSearch.Hit>();
            for (NotesSearch.Hit hit : state.hits()) {
                var match = NotesSearch.commonMatch(hit);
                groups.computeIfAbsent(match.target().key(), ignored -> new Group(match.target())).add(match);
                originals.put(match, hit);
            }
            for (NotesSearch.Issue issue : state.issues()) issues.add(new ProjectSearch.Issue(issue.id(), issue.reason()));
            originalHits = java.util.Collections.unmodifiableMap(originals);
            adoptedHits = state.hits(); adoptedIssues = state.issues();
        }
        for (Group group : groups.values()) if (group.stale != state.stale()) { group.stale = state.stale(); changed = true; }
        if (changed) rebuild();
        resultGeneration = state.resultGeneration();
        pending = state.pending(); running = state.running(); stale = state.stale();
        scanned = state.progress().notes(); skipped = state.progress().skipped(); error = state.error();
        var terminal = state.finished();
        finished = terminal == null ? null : new ProjectSearch.Finished(ProjectSearch.Outcome.valueOf(terminal.outcome().name()),
            terminal.notes(), terminal.matches(), terminal.skipped(), terminal.reason());
        dirty = finished == null && !pending && !running;
    }
    private void rebuildScopes() {
        rebuildScopes(scopes == null ? Set.of(dev.tuink.notes.NoteGroups.Scope.all()) : selectedScopes());
    }
    private void rebuildScopes(Set<dev.tuink.notes.NoteGroups.Scope> selected) {
        ArrayList<MultiSelectDropDown.Option<dev.tuink.notes.NoteGroups.Scope>> options = new ArrayList<>();
        options.add(new MultiSelectDropDown.Option<>(dev.tuink.notes.NoteGroups.Scope.all(), "All notes"));
        options.add(new MultiSelectDropDown.Option<>(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""), "Favorite"));
        options.add(new MultiSelectDropDown.Option<>(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, ""), "Tags"));
        options.add(new MultiSelectDropDown.Option<>(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TRASH, ""), "Trash"));
        var paths = new java.util.TreeSet<>(tags);
        selected.stream().map(dev.tuink.notes.NoteGroups.Scope::tag).filter(tag -> !tag.isEmpty()).forEach(paths::add);
        for (String tag : paths) options.add(new MultiSelectDropDown.Option<>(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, tag),
            tag + (tags.contains(tag) ? "" : " (0)")));
        if (scopes == null) scopes = new MultiSelectDropDown<>(options, selected, "No areas");
        else { scopes.options(options); scopes.setSelectedValues(selected); }
    }
    static int minimumHeight(NotesSearchPanel panel, int width) { return ProjectSearchView.minimumHeight(panel, width); }
    Placement place(Rect bounds, boolean focused, boolean interactive) {
        return new Placement(this, super.place(bounds, focused, interactive, null), originalHits);
    }
    /** Compatibility action envelope; all geometry, input and painting belong to the common view. */
    record Placement(NotesSearchPanel panel, ProjectSearchView.Placement shared,
                     Map<ProjectSearch.Match, NotesSearch.Hit> originals) {
        Rect bounds() { return shared.bounds(); }
        FocusScope<Target, ProjectSearchPanel.Kind> scope() { return shared.scope(); }
        ListView.Placement list() { return shared.list(); }
        long generation() { return shared.generation(); }
        boolean focused() { return shared.focused(); }
        boolean interactive() { return shared.interactive(); }
        boolean popupOpen() { return shared.popupOpen(); }
        Optional<Point> cursor() { return shared.cursor(); }
        @SuppressWarnings("unchecked")
        MultiSelectDropDown<dev.tuink.notes.NoteGroups.Scope>.Placement selector() {
            return (MultiSelectDropDown<dev.tuink.notes.NoteGroups.Scope>.Placement) shared.popups().stream()
                .filter(popup -> popup.target() == Target.SCOPE).map(ProjectSearchView.Popup::placement).findFirst().orElse(null);
        }
        List<Row> rows() {
            return java.util.Collections.unmodifiableList(new AbstractList<>() {
                @Override public int size() { return shared.capturedRows().size(); }
                @Override public Row get(int index) {
                    var row = shared.capturedRows().get(index);
                    return new Row(row.text(), row.group(), row.match() == null ? null : originals.get(row.match()),
                        row.match() == null ? 0 : matchPrefix(row.match()).length());
                }
            });
        }
        Action handle(TuiInputEvent event, WindowPointerCapture capture, Object surface) {
            return action(shared.handle(event, capture, surface));
        }
        Action action(ProjectSearchPanel.Kind output) {
            if (output == ProjectSearchPanel.Kind.SCOPE_CHANGED) panel.noteScope = panel.scopes.highlightedValue();
            Kind kind = switch (output) {
                case CHANGED -> Kind.CHANGED;
                case FIND -> Kind.REQUEST;
                case STOP -> Kind.STOP;
                case SCOPE_CHANGED -> Kind.SCOPE;
                case OPEN -> Kind.OPEN_HIT;
                default -> Kind.NONE;
            };
            var opened = shared.openedMatch();
            return new Action(kind, panel.noteScope, kind == Kind.OPEN_HIT && opened != null ? originals.get(opened) : null,
                generation(), panel.selectedScopes());
        }
        void paint(Canvas canvas, Theme theme) { shared.paint(canvas, theme); }
    }
}
