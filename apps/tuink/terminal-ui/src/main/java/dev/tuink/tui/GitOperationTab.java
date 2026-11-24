package dev.tuink.tui;

import dev.tuink.project.git.GitPath;
import dev.tuink.workbench.git.RepositoryOperationSession;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** An explicit, readable log snapshot: background output cannot move the reader's selection. */
final class GitOperationTab extends GitFileTab {
    final String operationId;
    final RepositoryOperationSession.Snapshot snapshot;
    GitOperationTab(RepositoryOperationSession.Snapshot snapshot, long generation, Consumer<String> copy) {
        super(header(snapshot), content(snapshot), "", generation, copy);
        this.snapshot = snapshot; operationId = snapshot.view().id();
        repositoryDirectory = Path.of(URI.create(snapshot.operation().location().workTree()));
    }
    private static List<String> header(RepositoryOperationSession.Snapshot snapshot) {
        var context = snapshot.operation();
        var result = snapshot.receipt();
        var lines = new java.util.ArrayList<String>();
        lines.addAll(List.of("Git operation · " + context.label(),
            "Repository: " + GitPath.display(Path.of(URI.create(context.location().workTree())).toString()),
            "Branch: " + GitPath.display(context.head().label()), "Target: " + context.target(), snapshot.view().message(),
            result == null ? "Result verification is pending" : "Verification: " + result.outcome(),
            "Captured stdout: " + snapshot.stdoutBytes() + " bytes · stderr: " + snapshot.stderrBytes() + " bytes",
            "Output snapshot · Alt+R refreshes · F8 → Current operation", ""));
        if (result != null && !result.objectId().isEmpty()) lines.add("Commit: " + result.objectId());
        return List.copyOf(lines);
    }
    private static List<String> content(RepositoryOperationSession.Snapshot snapshot) {
        var lines = new java.util.ArrayList<String>();
        var result = snapshot.receipt();
        if (result != null) for (var item : result.items()) lines.add(item.target() + " · " + item.outcome() + " · " + item.message() + "\n");
        for (var line : snapshot.lines()) lines.add(line + "\n");
        return List.copyOf(lines);
    }
    @Override public String qualifier() { return "Operation details"; }
    @Override public Path captionPath() { return repositoryDirectory; }
    @Override String status() { return "Operation details · " + positionStatus() + " · Ctrl+F Find · Ctrl+C Copy · Alt+R Refresh"; }
}
