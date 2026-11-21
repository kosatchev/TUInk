package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import java.io.IOException;
import java.util.List;

/** Read-only history over pinned commits; root and shallow-boundary commits are distinguished. */
final class GitHistoryReader {
    private final GitReadContext read;
    private final int limit;
    GitHistoryReader(GitReadContext read, int limit) { this.read = read; this.limit = limit; }
    Page page(PageRequest request) throws IOException, InterruptedException {
        verify(request.target()); String version = read.historyVersion();
        if (!request.traversalVersion().isEmpty() && !request.traversalVersion().equals(version)) throw changed();
        boolean shallow = GitReadContext.utf8(read.query(true, "rev-parse", "--is-shallow-repository")).strip().equals("true");
        byte[] bytes = request.target().objectId().isEmpty() ? new byte[0] : read.query(true, "log", "-z", "--no-patch", "--no-show-signature",
            "--no-notes", "--no-decorate", "--no-color", "--encoding=UTF-8", "--topo-order", "--format=%H%x00%P%x00%an%x00%aI%x00%s",
            "--skip=" + request.offset(), "--max-count=" + (request.size() + 1), request.target().objectId(), "--");
        var result = GitHistoryRecords.page(request, bytes, shallow, version);
        verify(request.target()); if (!version.equals(read.historyVersion())) throw changed(); return result;
    }
    RepositoryHistory.CommitFiles files(CommitRequest request) throws IOException, InterruptedException {
        verify(request); String oid = request.commit().objectId();
        var parents = GitHistoryRecords.parents(read.object("commit", oid, 128 * 1024));
        String base = parents.isEmpty() ? "" : parents.getFirst();
        if (!base.isEmpty() && read.run(true, "cat-file", "-e", base + "^{commit}").exitCode() != 0)
            throw GitReadContext.invalid("Parent commit is unavailable (shallow history or missing object)");
        var changes = GitTreeReader.changes(read, base, oid, limit); verify(request);
        return new RepositoryHistory.CommitFiles(request, base, parents, changes.changes(), changes.truncated());
    }
    FileDiff diff(FileRequest request) throws IOException, InterruptedException {
        verify(request.files().request()); var files = request.files();
        var text = GitTreeReader.text(read, request.change(), files.baseObject().isEmpty() ? "Empty tree" : "Parent @" + shortId(files.baseObject()),
            "Commit @" + shortId(files.request().commit().objectId()));
        verify(files.request()); return new FileDiff(request, text);
    }
    Version version(VersionRequest request) throws IOException, InterruptedException {
        var files = request.file().files(); verify(files.request()); var change = request.file().change();
        boolean before = request.side() == Side.BEFORE;
        GitPath path = before ? change.beforePath() : change.afterPath();
        String commit = before ? files.baseObject() : files.request().commit().objectId();
        if (path == null || commit.isEmpty()) throw GitReadContext.invalid("No " + (before ? "before" : "after") + " version for this change");
        String oid = before ? change.beforeObject() : change.afterObject(), mode = before ? change.beforeMode() : change.afterMode();
        List<String> lines; String notice = "";
        if (mode.equals("160000") || mode.equals("040000")) {
            lines = List.of(); notice = "Non-blob entry: " + oid;
        } else {
            lines = GitComparison.lines(read.blob(oid));
            if (lines == null) { lines = List.of(); notice = "Binary or non-UTF-8 content: text is unavailable"; }
            else if (mode.equals("120000")) notice = "Symbolic link target (stored text)";
        }
        verify(files.request()); return new Version(request, commit, path, oid, mode, lines, notice);
    }
    private void verify(Target target) throws IOException, InterruptedException {
        read.verify(target.context().head());
        if (target.branch() != null) read.verifyRef(target.branch().fullName(), target.branch().objectId());
    }
    private void verify(CommitRequest request) throws IOException, InterruptedException {
        verify(request.target());
        if (!request.page().traversalVersion().equals(read.historyVersion())) throw changed();
        if (read.run(true, "merge-base", "--is-ancestor", request.commit().objectId(), request.target().objectId()).exitCode() != 0)
            throw GitReadContext.changed("Commit is no longer available in this history; refresh history");
    }
    private static GitProcess.Failure changed() { return GitReadContext.changed("History boundaries changed; refresh history"); }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
}
