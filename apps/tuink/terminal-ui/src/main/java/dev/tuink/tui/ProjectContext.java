package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import java.nio.file.Path;

/** Window-owned working folder. Dock attachment and visibility do not change its lifetime. */
final class ProjectContext implements dev.tuink.workbench.jvm.search.ProjectSearchController.Project {
    private final dev.tuink.workbench.context.ProjectContext<Path> context = new dev.tuink.workbench.context.ProjectContext<>();
    public Path root() { return context.root(); }
    public long generation() { return context.generation(); }
    void open(Path value) { context.open(value.toAbsolutePath().normalize()); }
    void close() { context.close(); }
}
