package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import dev.tuiframe.explorer.file.PathLabels;
import dev.tuink.editor.search.SearchOptions;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Function;

/** Owner-only mapping between search controls and the detached search state protocol. */
final class ProjectSearchStateAdapter implements ProjectSearchController.Port {
    private final Thread owner = Thread.currentThread();
    private final ProjectSearchPanel panel;
    ProjectSearchStateAdapter(ProjectSearchPanel panel) { this.panel = Objects.requireNonNull(panel); }
    @Override public ProjectSearchController.Input input() {
        requireOwner();
        return new ProjectSearchController.Input(panel.query.text(), panel.options(),
            panel.preferences, panel.includes.text(), panel.excludes.text(), panel.respectIgnore, panel.hidden, panel.encoding, panel.scope);
    }
    @Override public void adopt(ProjectSearchController.Observation observation) { requireOwner(); panel.adopt(observation); }
    @Override public Function<Path, String> labels(Path root) { requireOwner(); return path -> PathLabels.relative(root, path); }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("Search controls belong to their owner thread"); }
}
