package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositorySnapshot.Change;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.workbench.git.RepositoryCoordinator;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.widget.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.Map;
import java.util.HashMap;
import java.util.function.Consumer;

/** Repository status presentation. Painting and navigation never invoke Git or inspect file bytes. */
final class GitPanel {
    private RepositoryCoordinator.Observation observation;
    private Set<String> dirtyBuffers = Set.of();
    private List<String> rows = List.of("Open a folder to view Git status");
    private ListView.State state = ListView.State.initial();
    private dev.tuink.project.git.RepositoryStash.Catalog stashes;
    private Map<Integer,GitStashWorkflow.Selected> stashTargets=Map.of();
    private Consumer<GitStashWorkflow.Selected> stashOpen=ignored->{};
    void onStash(Consumer<GitStashWorkflow.Selected> action) { stashOpen=Objects.requireNonNull(action); }
    GitStashWorkflow.Selected stashSelection() { return stashTargets.get(state.selectedIndex()); }
    void adoptStashes(dev.tuink.project.git.RepositoryStash.Catalog catalog) {
        if(Objects.equals(stashes,catalog))return;
        stashes=catalog;groupsChanged=true;if(observation!=null)adopt(observation,dirtyBuffers);
    }
    record Selection(RepositoryComparison.Request request, long generation) {}
    private Map<Integer, RepositoryComparison.Request> targets = Map.of();
    private Consumer<Selection> open = ignored -> {}, index = ignored -> {};
    private Consumer<Path> unsavedOpen = ignored -> {};
    private final Set<String> collapsed = new java.util.HashSet<>();
    private Map<Integer,String> headers = Map.of(), unsavedTargets = Map.of();
    private boolean groupsChanged;
    private UiSymbols rowSymbols;
    void onIndex(Consumer<Selection> action) { index = Objects.requireNonNull(action); }
    void onUnsaved(Consumer<Path> action) { unsavedOpen = Objects.requireNonNull(action); }
    private final dev.tuiframe.input.ClickTracker<Integer> clicks = new dev.tuiframe.input.ClickTracker<>();
    String selectionStatus() {
        var selected = targets.get(state.selectedIndex());
        return selected == null ? "" : (selected.kind() == RepositoryComparison.Kind.STAGED ? "Staged" : "Unstaged")
            + UiSymbols.label(" · ") + selected.entry().path().label();
    }
    void onOpen(Consumer<Selection> open) { this.open = Objects.requireNonNull(open); }
    Selection selection() {
        var request = targets.get(state.selectedIndex());
        return request == null || observation == null ? null : new Selection(request, observation.generation());
    }
    void adopt(RepositoryCoordinator.Observation value, Set<String> dirtyBuffers) {
        var symbols = UiSymbols.current();
        if (!groupsChanged && rowSymbols == symbols && Objects.equals(observation, value) && this.dirtyBuffers.equals(dirtyBuffers)) return;
        rowSymbols = symbols;
        boolean sameContext = observation != null && observation.generation() == value.generation()
            && (!(observation.result() instanceof RepositoryService.Ready before) || !(value.result() instanceof RepositoryService.Ready after)
                || before.snapshot().location().equals(after.snapshot().location()));
        var previousStash=sameContext?stashTargets.get(state.selectedIndex()):null;
        var previous = sameContext ? targets.get(state.selectedIndex()) : null;
        String previousHeader = sameContext ? headers.get(state.selectedIndex()) : null;
        String previousUnsaved = sameContext ? unsavedTargets.get(state.selectedIndex()) : null;
        var anchor = sameContext ? targets.get(state.firstVisibleIndex()) : null;
        int oldSelected = state.selectedIndex(), first = sameContext ? state.firstVisibleIndex() : 0;
        clicks.cancel();
        observation = value; this.dirtyBuffers = Set.copyOf(dirtyBuffers);
        if (!sameContext) collapsed.clear();
        groupsChanged = false;
        var nextTargets = new HashMap<Integer, RepositoryComparison.Request>();
        var nextHeaders = new HashMap<Integer,String>(); var nextUnsaved = new HashMap<Integer,String>();
        var nextStashes=new HashMap<Integer,GitStashWorkflow.Selected>();
        rows = rows(value, dirtyBuffers, nextTargets, nextHeaders, nextUnsaved,nextStashes); targets = Map.copyOf(nextTargets);stashTargets=Map.copyOf(nextStashes);
        headers = Map.copyOf(nextHeaders); unsavedTargets = Map.copyOf(nextUnsaved);
        int selected = rowFor(previous);
        if (previousHeader != null) selected = rowFor(headers, previousHeader);
        else if (previousUnsaved != null) selected = rowFor(unsavedTargets, previousUnsaved);
        if(previousStash!=null&&stashes!=null&&previousStash.catalog().version().equals(stashes.version()))
            selected=stashTargets.entrySet().stream().filter(e->e.getValue().entry().equals(previousStash.entry())).mapToInt(Map.Entry::getKey).min().orElse(-1);
        if (selected < 0) selected = targets.keySet().stream().mapToInt(Integer::intValue)
            .boxed().min(java.util.Comparator.comparingInt(row -> Math.abs(row - oldSelected))).orElse(-1);
        int anchored = rowFor(anchor);
        if (previous != null && selected >= 0 && targets.get(selected).kind() != previous.kind())
            first = Math.max(0, selected - Math.max(0, oldSelected - first));
        else if (anchored >= 0) first = anchored;
        else if (previous != null && first > 0 && selected >= 0) first = Math.max(0, first + selected - oldSelected);
        state = new ListView.State(selected, first, sameContext ? state.drag() : null);
    }
    private static int rowFor(Map<Integer, String> rows, String value) {
        return rows.entrySet().stream().filter(entry -> entry.getValue().equals(value))
            .mapToInt(Map.Entry::getKey).min().orElse(-1);
    }
    private int rowFor(RepositoryComparison.Request previous) {
        if (previous == null) return -1;
        var candidates = targets.entrySet().stream()
            .filter(entry -> entry.getValue().entry().path().equals(previous.entry().path())).toList();
        return candidates.stream().filter(entry -> entry.getValue().kind() == previous.kind()).mapToInt(Map.Entry::getKey).findFirst()
            .orElseGet(() -> candidates.stream().mapToInt(Map.Entry::getKey).min().orElse(-1));
    }

    List<String> rows() { return rows; }
    int firstVisible() { return state.firstVisibleIndex(); }
    private List<String> rows(RepositoryCoordinator.Observation value, Set<String> dirty, Map<Integer, RepositoryComparison.Request> targets, Map<Integer,String> headers, Map<Integer,String> unsavedTargets,Map<Integer,GitStashWorkflow.Selected> stashRows) {
        var rows = new ArrayList<String>();
        if (value.workingFolder() == null) return List.of("Open a folder to view Git status");
        if (value.refreshing()) rows.add(value.result() == null ? UiSymbols.label("Reading Git status…") : UiSymbols.label("Refreshing · previous status"));
        if (value.result() instanceof RepositoryService.NotRepository) rows.add("No Git repository in this folder");
        else if (value.result() instanceof RepositoryService.Cancelled) rows.add("Git refresh cancelled");
        else if (value.result() instanceof RepositoryService.Failure failed) rows.add(failed.message());
        else if (value.result() instanceof RepositoryService.Ready ready) {
            RepositorySnapshot snapshot = ready.snapshot();
            Path root = Path.of(URI.create(snapshot.location().workTree()));
            rows.add("Repository: " + GitPath.display(root.toString()));
            rows.add("Branch: " + snapshot.head().label());
            if (!snapshot.head().upstream().isEmpty()) {
                rows.add("Upstream (local): " + GitPath.display(snapshot.head().upstream())
                    + UiSymbols.label(" ↑") + snapshot.head().ahead() + UiSymbols.label(" ↓") + snapshot.head().behind());
                rows.add("Last fetch: unknown");
            }
            long unsaved = dirty.stream().map(URI::create).map(Path::of).filter(path -> path.startsWith(root)).count();
            if (unsaved != 0) rows.add("Unsaved buffers: " + unsaved + UiSymbols.label(" · separate from disk"));
            var unsavedPaths = dirty.stream().filter(uri -> {
                try { return Path.of(URI.create(uri)).startsWith(root); } catch (IllegalArgumentException invalid) { return false; }
            }).sorted().toList();
            if (!unsavedPaths.isEmpty()) {
                headers.put(rows.size(), "Unsaved"); rows.add((collapsed.contains("Unsaved") ? UiSymbols.label("▸ ") : UiSymbols.label("▾ ")) + "Unsaved (" + unsavedPaths.size() + ")");
                if (!collapsed.contains("Unsaved")) for (String uri : unsavedPaths) {
                    unsavedTargets.put(rows.size(), uri); rows.add(UiSymbols.label(" ● ") + GitPath.display(root.relativize(Path.of(URI.create(uri))).toString()));
                }
            }
            group(rows, "Conflicts", snapshot.entries().stream().filter(RepositorySnapshot.Entry::conflict).toList(), dirty, root, false, snapshot, targets, headers);
            group(rows, "Staged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.staged()).toList(), dirty, root, true, snapshot, targets, headers);
            group(rows, "Unstaged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.unstaged()).toList(), dirty, root, false, snapshot, targets, headers);
            group(rows, "Untracked", snapshot.entries().stream().filter(RepositorySnapshot.Entry::untracked).toList(), dirty, root, false, snapshot, targets, headers);
            if(stashes!=null&&stashes.snapshot().location().equals(snapshot.location())&&!stashes.entries().isEmpty()) {
                headers.put(rows.size(),"Stashes");rows.add((collapsed.contains("Stashes")?UiSymbols.label("▸ "):UiSymbols.label("▾ "))+"Stashes ("+stashes.entries().size()+")");
                if(!collapsed.contains("Stashes"))for(var entry:stashes.entries()) {
                    var target=new GitStashWorkflow.Selected(stashes,entry);stashRows.put(rows.size(),target);
                    rows.add(UiSymbols.label(" ◆ ")+entry.selector()+UiSymbols.label(" · ")+GitPath.display(entry.message()));
                    stashRows.put(rows.size(),target);rows.add("   "+GitPath.display(entry.branch())+UiSymbols.label(" · ")+java.time.Instant.ofEpochSecond(entry.timestamp())+UiSymbols.label(" · ")+entry.objectId().substring(0,7));
                }
                if(stashes.truncated())rows.add("Stash list limited to 500 entries");
            }
            if (snapshot.truncated()) rows.add("Status incomplete: entry limit reached");
            else if (snapshot.entries().isEmpty()) rows.add("Working tree clean");
        }
        return List.copyOf(rows);
    }
    private void group(List<String> rows, String title, List<RepositorySnapshot.Entry> entries, Set<String> dirty, Path root, boolean staged,
        RepositorySnapshot snapshot, Map<Integer, RepositoryComparison.Request> targets, Map<Integer,String> headers) {
        if (entries.isEmpty()) return;
        headers.put(rows.size(), title);
        rows.add((collapsed.contains(title) ? UiSymbols.label("▸ ") : UiSymbols.label("▾ ")) + title + " (" + entries.size() + ")");
        if (collapsed.contains(title)) return;
        for (var entry : entries) {
            boolean unsaved = !dirty.isEmpty() && GitPaths.resolveIfSupported(root,entry.path()).map(Path::toUri).map(URI::toString).filter(dirty::contains).isPresent();
            String rename = entry.originalPath() == null ? "" : entry.originalPath().label() + UiSymbols.label(" → ");
            var sub = entry.submodule();
            String submodule = !sub.present() ? "" : " [submodule" + (sub.commitChanged() ? ", commit" : "")
                + (sub.trackedDirty() ? ", modified" : "") + (sub.untrackedDirty() ? ", untracked" : "") + "]";
            String status = entry.conflict() ? "" + marker(entry.index()) + marker(entry.workTree())
                : "" + marker(staged ? entry.index() : entry.workTree());
            targets.put(rows.size(), new RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry,
                staged ? RepositoryComparison.Kind.STAGED : RepositoryComparison.Kind.UNSTAGED));
            rows.add(" " + status + " " + rename + entry.path().label()
                + (unsaved ? " [unsaved buffer]" : "") + submodule);
        }
    }
    private static char marker(Change change) {
        return switch (change) { case NONE -> ' '; case ADDED -> 'A'; case MODIFIED -> 'M'; case DELETED -> 'D';
            case RENAMED -> 'R'; case COPIED -> 'C'; case TYPE_CHANGED -> 'T'; case UNMERGED -> 'U'; case UNTRACKED -> '?'; };
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) {
        var view = new ListView(rows.size(), rows::get, state).layout(bounds);
        state = view.state();
        return new Placement(view, focused, enabled);
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final ListView.Placement view;
        private final boolean focused, enabled;
        private final Map<Integer, RepositoryComparison.Request> capturedTargets = targets;
        private final Map<Integer,GitStashWorkflow.Selected> capturedStashes=stashTargets;
        private final Map<Integer,String> capturedHeaders = headers, capturedUnsaved = unsavedTargets;
        private final long generation = observation == null ? -1 : observation.generation();
        Placement(ListView.Placement view, boolean focused, boolean enabled) {
            this.view = view; this.focused = focused; this.enabled = enabled;
        }
        @Override public Rect bounds() { return view.bounds(); }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {
            view.paint(canvas, theme, new WidgetState(focused && enabled, enabled));
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            clicks.beforeInput(event);
            if (context.focused() && context.enabled() && (event instanceof dev.tuiframe.input.KeyStroke key
                && key.key() == dev.tuiframe.input.KeyStroke.Key.SPACE && key.modifiers().isEmpty()
                || event instanceof dev.tuiframe.input.TextInput text && text.text().equals(" "))) {
                var selected = capturedTargets.get(state.selectedIndex());
                if (selected != null) index.accept(new Selection(selected, generation));
                return InteractionResult.handled();
            }
            var result = view.handle(event, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) state = changed.state();
                else if (action instanceof ListView.Activated activated) activate(activated.itemIndex());
                else if (action instanceof ListView.ItemPressed item) {
                    state = item.state(); long now = System.nanoTime();
                    if (clicks.press(item.itemIndex(), now)) activate(item.itemIndex());
                }
            });
            return result;
        }
        private void activate(int row) {
            var group = capturedHeaders.get(row);
            if (group != null) {
                if (!collapsed.add(group)) collapsed.remove(group);
                groupsChanged = true; adopt(observation, dirtyBuffers);
                int header = headers.entrySet().stream().filter(e -> e.getValue().equals(group)).mapToInt(Map.Entry::getKey).findFirst().orElse(0);
                state = new ListView.State(header, Math.min(state.firstVisibleIndex(), header)); return;
            }
            var stash=capturedStashes.get(row);if(stash!=null){stashOpen.accept(stash);return;}
            var uri = capturedUnsaved.get(row); if (uri != null) { unsavedOpen.accept(Path.of(URI.create(uri))); return; }
            var target = capturedTargets.get(row); if (target != null) open.accept(new Selection(target, generation));
        }
        @Override public boolean pointerCaptureActive() { return view.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = view.cancelPointerCapture(reason);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            return result;
        }
    }
}
