package dev.tuink.compat;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositoryLimits;
import dev.tuink.project.git.RepositoryCapabilities;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryDiff;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryOperation;
import dev.tuink.project.git.RepositoryRefs;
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
        var nestedSnapshot = new RepositorySnapshot(snapshot.location(), snapshot.head(), snapshot.entries(), false, "file:///repo/nested/");
        if (!snapshot.physicalWorkingFolder().equals(snapshot.location().workTree())
            || !nestedSnapshot.physicalWorkingFolder().equals("file:///repo/nested/")) throw new AssertionError("Portable working-folder identity unavailable");
        if (!(service.status("file:///repo/", () -> false) instanceof RepositoryService.Ready ready)
            || !ready.snapshot().head().label().equals("main (no commits)")) throw new AssertionError("Portable Git API unavailable");
        var entry = new RepositorySnapshot.Entry(path, null, RepositorySnapshot.Change.ADDED,
            RepositorySnapshot.Change.NONE, false, RepositorySnapshot.Submodule.NONE);
        var request = new RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry, RepositoryComparison.Kind.STAGED);
        var comparison = new RepositoryComparison.Snapshot(request, new RepositoryComparison.Version("", "", "a".repeat(64), 1),
            List.of(new dev.tuink.editor.diff.TextComparison.Row('+', -1, 0, 0, "new")), List.of(0),
            new RepositoryComparison.Source("file:///repo/note.md", "a".repeat(64), 1, List.of("new")), false, "");
        if (!comparison.rows().get(0).label().contains("new") || service.comparisonCurrent(comparison, () -> false)
            || !(service.compare(request, () -> false) instanceof RepositoryComparison.Failure))
            throw new AssertionError("Portable comparison API unavailable");
        var stage = new RepositoryStage.Request(comparison);
        if (stage.applicable() || !(service.stage(stage, () -> false) instanceof RepositoryStage.Failure))
            throw new AssertionError("Portable staging API unavailable");
        if (service.stageOperation(stage, RepositoryOperation.Monitor.NONE, () -> false).state().outcome() != RepositoryStage.Outcome.UNKNOWN
                || service.stageState(stage, "").outcome() != RepositoryStage.Outcome.UNKNOWN
                || RepositoryOperation.Phase.PUBLISHING.stoppable() || RepositoryOperation.Phase.RECONCILING.stoppable())
            throw new AssertionError("Portable operation API unavailable");
        if (RepositoryLimits.defaults().diffBytes() != 1024 * 1024
                || !(service.capabilities(null, () -> false) instanceof RepositoryCapabilities.Failure))
            throw new AssertionError("Portable Git settings and capabilities API unavailable");
        var context = new RepositoryBranches.Request(snapshot.location(), snapshot.head());
        var refTarget = new RepositoryRefs.Target(snapshot.location(),snapshot.head(),"","a".repeat(40),"a".repeat(40));
        if(!(service.refPreview(refTarget,()->false) instanceof RepositoryRefs.Failure)||!RepositoryRefs.validName("feature/new")||RepositoryRefs.validName("bad..name"))
            throw new AssertionError("Portable ref mutation API unavailable");
        var ref = new RepositoryBranches.Ref("refs/heads/topic", "topic", "b".repeat(40), RepositoryBranches.Scope.LOCAL,
            "subject", "", "", RepositoryBranches.Tracking.NONE, 0, 0);
        var treeRequest = new RepositoryBranches.ComparisonRequest(context, ref, RepositoryBranches.Mode.MERGE_BASE);
        var change = new RepositoryBranches.Change(RepositoryBranches.ChangeKind.ADDED, null, path, "000000", "100644", "", "c".repeat(40));
        var trees = new RepositoryBranches.Comparison(treeRequest, "a".repeat(40), ref.objectId(), List.of(change), false);
        RepositoryDiff diff = new RepositoryBranches.FileDiff(new RepositoryBranches.FileRequest(trees, change),
            new dev.tuink.editor.diff.TextComparison(comparison.rows(), comparison.hunks(), false, ""));
        if (diff.source() != null || !diff.path().equals(path) || !diff.label().contains("From merge base")
            || !(service.branches(context, () -> false) instanceof RepositoryBranches.Failure)
            || !(service.compareBranches(treeRequest, () -> false) instanceof RepositoryBranches.Failure)
            || !(service.compareBranchFile(new RepositoryBranches.FileRequest(trees, change), () -> false) instanceof RepositoryBranches.Failure))
            throw new AssertionError("Portable branch API unavailable");
        var historyTarget = new RepositoryHistory.Target(context, ref);
        var historyRequest = new RepositoryHistory.PageRequest(historyTarget, 0, 2, "");
        var commit = new RepositoryHistory.Commit(ref.objectId(), List.of(), "author", "2026-11-16", "subject");
        var page = new RepositoryHistory.Page(historyRequest, List.of(commit), false, false, "d".repeat(64));
        var commitRequest = new RepositoryHistory.CommitRequest(page, commit);
        var files = new RepositoryHistory.CommitFiles(commitRequest, "", List.of(), List.of(change), false);
        var historyFile = new RepositoryHistory.FileRequest(files, change);
        var versionRequest = new RepositoryHistory.VersionRequest(historyFile, RepositoryHistory.Side.AFTER);
        var version = new RepositoryHistory.Version(versionRequest, commit.objectId(), path, "c".repeat(40), "100644", List.of("new\n"), "");
        RepositoryDiff commitDiff = new RepositoryHistory.FileDiff(historyFile, new dev.tuink.editor.diff.TextComparison(comparison.rows(), comparison.hunks(), false, ""));
        if (!version.commitObject().equals(commit.objectId()) || commitDiff.source() != null
            || !(service.history(historyRequest, () -> false) instanceof RepositoryHistory.Failure)
            || !(service.commitFiles(commitRequest, () -> false) instanceof RepositoryHistory.Failure)
            || !(service.commitDiff(historyFile, () -> false) instanceof RepositoryHistory.Failure)
            || !(service.historicalFile(versionRequest, () -> false) instanceof RepositoryHistory.Failure))
            throw new AssertionError("Portable history API unavailable");
    }
}
