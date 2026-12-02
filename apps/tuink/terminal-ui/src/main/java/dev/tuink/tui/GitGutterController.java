package dev.tuink.tui;

import dev.tuink.core.EditorEngine;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.workbench.jvm.git.GitGutterWorkflow;
import java.nio.file.Path;

/** Applies the shared committed-baseline workflow to the terminal editing backend. */
final class GitGutterController implements AutoCloseable {
    private final GitGutterWorkflow<EditorEngine> workflow;
    GitGutterController(RepositoryService service, Runnable wakeup) {
        workflow = new GitGutterWorkflow<>(service, wakeup,
            (engine, baseline) -> engine.setRepositoryGutterBaseline(baseline.repository(), baseline.lines()));
    }
    boolean ready() { return workflow.ready(); }
    void update(EditorEngine engine, Path path, RepositorySnapshot repository, int diffKiB) {
        var mode = engine == null ? DocumentOpenMode.DETECT : DocumentOpenMode.forMetadata(engine.model().fileMetadata());
        workflow.update(engine, mode, path, repository, diffKiB);
    }
    @Override public void close() { workflow.close(); }
}
