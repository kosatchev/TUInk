package dev.tuink.tui;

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
    final GitBranchesPanel branches = new GitBranchesPanel();
    private boolean browsing;
    boolean browsing() { return browsing; }
    void showBranches() { browsing = true; branches.requestCatalog(); }
    void showStatus() { browsing = false; }
    TextField focusedField() { return browsing ? branches.focusedField() : null; }
    String selectionStatus() { return browsing ? branches.selectionStatus() : ""; }
    record Selection(RepositoryComparison.Request request, long generation) {}
    private Map<Integer, RepositoryComparison.Request> targets = Map.of();
    private Consumer<Selection> open = ignored -> {};
    private int pressed = -1;
    private long pressedAt;
    void onOpen(Consumer<Selection> open) { this.open = Objects.requireNonNull(open); }
    void adopt(RepositoryCoordinator.Observation value, Set<String> dirtyBuffers) {
        if (Objects.equals(observation, value) && this.dirtyBuffers.equals(dirtyBuffers)) return;
        branches.context(value.generation());
        if (observation == null || observation.generation() != value.generation()) { state = ListView.State.initial(); pressed = -1; }
        var previous = targets.get(state.selectedIndex());
        observation = value; this.dirtyBuffers = Set.copyOf(dirtyBuffers);
        var nextTargets = new HashMap<Integer, RepositoryComparison.Request>();
        rows = rows(value, dirtyBuffers, nextTargets); targets = Map.copyOf(nextTargets);
        int selected = targets.entrySet().stream().filter(entry -> entry.getValue().equals(previous)).mapToInt(Map.Entry::getKey).findFirst()
            .orElseGet(() -> targets.keySet().stream().mapToInt(Integer::intValue).min().orElse(-1));
        state = new ListView.State(selected, state.firstVisibleIndex());
    }
    List<String> rows() { return rows; }
    private static List<String> rows(RepositoryCoordinator.Observation value, Set<String> dirty, Map<Integer, RepositoryComparison.Request> targets) {
        var rows = new ArrayList<String>();
        if (value.workingFolder() == null) return List.of("Open a folder to view Git status");
        if (value.refreshing()) rows.add(value.result() == null ? "Reading Git status…" : "Refreshing · previous status");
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
                    + " ↑" + snapshot.head().ahead() + " ↓" + snapshot.head().behind());
                rows.add("Last fetch: unknown");
            }
            long unsaved = dirty.stream().map(URI::create).map(Path::of).filter(path -> path.startsWith(root)).count();
            if (unsaved != 0) rows.add("Unsaved buffers: " + unsaved + " · separate from disk");
            group(rows, "Conflicts", snapshot.entries().stream().filter(RepositorySnapshot.Entry::conflict).toList(), dirty, root, false, snapshot, targets);
            group(rows, "Staged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.staged()).toList(), dirty, root, true, snapshot, targets);
            group(rows, "Unstaged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.unstaged()).toList(), dirty, root, false, snapshot, targets);
            group(rows, "Untracked", snapshot.entries().stream().filter(RepositorySnapshot.Entry::untracked).toList(), dirty, root, false, snapshot, targets);
            if (snapshot.truncated()) rows.add("Status incomplete: entry limit reached");
            else if (snapshot.entries().isEmpty()) rows.add("Working tree clean");
        }
        return List.copyOf(rows);
    }
    private static void group(List<String> rows, String title, List<RepositorySnapshot.Entry> entries, Set<String> dirty, Path root, boolean staged,
        RepositorySnapshot snapshot, Map<Integer, RepositoryComparison.Request> targets) {
        if (entries.isEmpty()) return;
        rows.add(title + " (" + entries.size() + ")");
        for (var entry : entries) {
            boolean unsaved = !dirty.isEmpty() && entry.path().utf8().map(root::resolve).map(Path::toUri).map(URI::toString).filter(dirty::contains).isPresent();
            String rename = entry.originalPath() == null ? "" : entry.originalPath().label() + " → ";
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
        if (browsing) return new Placement(branches.place(bounds, focused, enabled), focused, enabled);
        var view = new ListView(rows.size(), rows::get, state).layout(bounds);
        state = view.state(); return new Placement(view, focused, enabled);
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        boolean browsing() { return browser != null; }
        private final ListView.Placement view;
        private final GitBranchesPanel.Placement browser;
        private final boolean focused, enabled;
        private final Map<Integer, RepositoryComparison.Request> capturedTargets = targets;
        private final long generation = observation == null ? -1 : observation.generation();
        Placement(ListView.Placement view, boolean focused, boolean enabled) { this.view = view; browser = null; this.focused = focused; this.enabled = enabled; }
        Placement(GitBranchesPanel.Placement browser, boolean focused, boolean enabled) { this.browser = browser; view = null; this.focused = focused; this.enabled = enabled; }
        @Override public Rect bounds() { return browser == null ? view.bounds() : browser.bounds(); }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) {
            if (browser != null) browser.paint(canvas, theme, new WidgetState(focused, enabled));
            else view.paint(canvas, theme, new WidgetState(focused, enabled));
        }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            if (browser != null) return browser.handle(event, context);
            var result = view.handle(event, context);
            result.output().ifPresent(action -> {
                if (action instanceof ListView.StateChanged changed) state = changed.state();
                else if (action instanceof ListView.Activated activated) activate(activated.itemIndex());
                else if (action instanceof ListView.ItemPressed item) {
                    state = item.state(); long now = System.nanoTime();
                    if (pressed == item.itemIndex() && now - pressedAt < 400_000_000L) { pressed = -1; activate(item.itemIndex()); }
                    else { pressed = item.itemIndex(); pressedAt = now; }
                }
            });
            return result;
        }
        private void activate(int row) {
            var target = capturedTargets.get(row); if (target != null) open.accept(new Selection(target, generation));
        }
        @Override public boolean pointerCaptureActive() { return browser == null ? view.pointerCaptureActive() : browser.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            if (browser != null) return browser.cancelPointerCapture(reason);
            var result = view.cancelPointerCapture(reason);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            return result;
        }
    }
}
