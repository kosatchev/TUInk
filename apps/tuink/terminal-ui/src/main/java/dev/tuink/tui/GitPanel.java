package dev.tuink.tui;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositorySnapshot.Change;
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

/** Repository status presentation. Painting and navigation never invoke Git or inspect file bytes. */
final class GitPanel {
    private RepositoryCoordinator.Observation observation;
    private Set<String> dirtyBuffers = Set.of();
    private List<String> rows = List.of("Open a folder to view Git status");
    private ListView.State state = ListView.State.initial();
    void adopt(RepositoryCoordinator.Observation value, Set<String> dirtyBuffers) {
        if (Objects.equals(observation, value) && this.dirtyBuffers.equals(dirtyBuffers)) return;
        if (observation == null || observation.generation() != value.generation()) state = ListView.State.initial();
        observation = value; this.dirtyBuffers = Set.copyOf(dirtyBuffers); rows = rows(value, dirtyBuffers);
    }
    List<String> rows() { return rows; }
    private static List<String> rows(RepositoryCoordinator.Observation value, Set<String> dirty) {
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
            group(rows, "Conflicts", snapshot.entries().stream().filter(RepositorySnapshot.Entry::conflict).toList(), dirty, root, false);
            group(rows, "Staged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.staged()).toList(), dirty, root, true);
            group(rows, "Unstaged", snapshot.entries().stream().filter(entry -> !entry.conflict() && entry.unstaged()).toList(), dirty, root, false);
            group(rows, "Untracked", snapshot.entries().stream().filter(RepositorySnapshot.Entry::untracked).toList(), dirty, root, false);
            if (snapshot.truncated()) rows.add("Status incomplete: entry limit reached");
            else if (snapshot.entries().isEmpty()) rows.add("Working tree clean");
        }
        return List.copyOf(rows);
    }
    private static void group(List<String> rows, String title, List<RepositorySnapshot.Entry> entries, Set<String> dirty, Path root, boolean staged) {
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
            rows.add(" " + status + " " + rename + entry.path().label()
                + (unsaved ? " [unsaved buffer]" : "") + submodule);
        }
    }
    private static char marker(Change change) {
        return switch (change) { case NONE -> ' '; case ADDED -> 'A'; case MODIFIED -> 'M'; case DELETED -> 'D';
            case RENAMED -> 'R'; case COPIED -> 'C'; case TYPE_CHANGED -> 'T'; case UNMERGED -> 'U'; case UNTRACKED -> '?'; };
    }
    Placement place(Rect bounds, boolean focused, boolean enabled) {
        var view = ListView.text(rows.size(), rows::get, state).layout(bounds);
        state = view.state(); return new Placement(view, focused, enabled);
    }
    final class Placement implements PlacedPointerCapture<ListView.Action> {
        private final ListView.Placement view;
        private final boolean focused, enabled;
        Placement(ListView.Placement view, boolean focused, boolean enabled) { this.view = view; this.focused = focused; this.enabled = enabled; }
        @Override public Rect bounds() { return view.bounds(); }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) { view.paint(canvas, theme, new WidgetState(focused, enabled)); }
        @Override public InteractionResult<ListView.Action> handle(TuiInputEvent event, FocusContext context) {
            var result = view.handle(event, context);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            return result;
        }
        @Override public boolean pointerCaptureActive() { return view.pointerCaptureActive(); }
        @Override public InteractionResult<ListView.Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            var result = view.cancelPointerCapture(reason);
            result.output().ifPresent(action -> { if (action instanceof ListView.StateChanged changed) state = changed.state(); });
            return result;
        }
    }
}
