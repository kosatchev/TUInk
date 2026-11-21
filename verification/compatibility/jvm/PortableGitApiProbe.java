package dev.tuink.compat;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** External Java 17 consumer: the repository model has no process, filesystem or frontend dependencies. */
public final class PortableGitApiProbe {
    public static void main(String[] args) {
        var path = new GitPath("note\n.md".getBytes(StandardCharsets.UTF_8));
        if (!path.label().equals("note\\n.md")) throw new AssertionError("Git filename display changed identity");
        var snapshot = new RepositorySnapshot(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.UNBORN, "main", "", "", 0, 0), List.of(), false);
        RepositoryService service = (folder, cancelled) -> new RepositoryService.Ready(snapshot);
        if (!(service.status("file:///repo/", () -> false) instanceof RepositoryService.Ready ready)
            || !ready.snapshot().head().label().equals("main (no commits)")) throw new AssertionError("Portable Git API unavailable");
    }
}
