package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuink.project.git.RepositoryHistory;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** A historical blob is an independent read-only subject, never a binding to the working file. */
final class GitRevisionTab extends GitFileTab {
    final RepositoryHistory.Version version;
    GitRevisionTab(RepositoryHistory.Version version, long generation, Consumer<String> copy) {
        super(List.of("Historical file · read only", "Commit: " + version.commitObject(), "Path: " + version.path().label(),
            "Blob: " + version.blobObject() + " [" + version.mode() + "]"), version.lines(), version.notice(), generation, copy);
        this.version = version;
    }
    @Override public String qualifier() { return "Revision @" + version.commitObject().substring(0, 12); }
    @Override public Path captionPath() {
        var location = version.request().file().files().request().target().context().location();
        return GitPaths.resolveIfSupported(Path.of(URI.create(location.workTree())), version.path()).orElse(null);
    }
    @Override String status() { return "Historical file @" + version.commitObject().substring(0, 12) + " · read only · "
        + version.path().label() + " · " + positionStatus() + " · Ctrl+F Find · Ctrl+C Copy"; }
}
