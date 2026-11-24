package dev.tuink.project.git.jvm;

import static dev.tuink.project.git.RepositoryHistory.MAX_REFS;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Read-only history over pinned commits; root and shallow-boundary commits are distinguished. */
final class GitHistoryReader {
    private final GitReadContext read;
    private final int limit;
    GitHistoryReader(GitReadContext read, int limit) { this.read = read; this.limit = limit; }
    Page page(PageRequest request) throws IOException, InterruptedException {
        int available = Math.min(request.size(), read.limits.historyCommits() - request.offset());
        if (available < 1) throw new GitProcess.Failure(RepositoryService.Problem.OUTPUT_LIMIT, "History limit: " + read.limits.historyCommits() + " commits");
        verify(request.target()); String version = version(request.target());
        if (!request.traversalVersion().isEmpty() && !request.traversalVersion().equals(version)) throw changed();
        boolean shallow = GitReadContext.utf8(read.query(true, "rev-parse", "--is-shallow-repository")).strip().equals("true");
        var arguments = new ArrayList<>(List.of("log", "-z", "--no-patch", "--no-show-signature",
            "--no-notes", "--no-decorate", "--no-color", "--encoding=UTF-8",
            request.target().order() == Order.TOPOLOGICAL ? "--topo-order" : "--date-order",
            request.target().filters().active()?"--format=%H%x00%P%x00%an%x00%ae%x00%aI%x00%B":"--format=%H%x00%P%x00%an%x00%aI%x00%s",
            "--skip=" + (request.target().filters().active()?0:request.offset()), "--max-count=" + (request.target().filters().active()?read.limits.historyCommits()+1:available+1)));
        arguments.addAll(request.target().roots()); arguments.add("--");if(!request.target().filters().path().isEmpty())arguments.add(request.target().filters().path());
        byte[] bytes = request.target().roots().isEmpty() ? new byte[0] : read.query(true, arguments.toArray(String[]::new));
        var result = request.target().filters().active()?GitHistoryRecords.filteredPage(request,bytes,shallow,version,read.limits.historyCommits()):GitHistoryRecords.page(request, bytes, shallow, version);
        if (result.commits().size() > available)
            result = new Page(request, result.commits().subList(0, available), true, shallow, version);
        if (shallow) {
            var boundaries = read.shallowRoots();
            result = new Page(request, result.commits().stream().map(commit -> new Commit(commit.objectId(), commit.parents(),
                commit.author(), commit.authoredAt(), commit.subject(), boundaries.contains(commit.objectId()),commit.message(),commit.authorEmail())).toList(),
                result.hasMore(), true, version,result.filterLimited());
        }
        verify(request.target()); if (!version.equals(version(request.target()))) throw changed(); return result;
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
        if (target.tag() != null) read.verifyTag(target.tag().fullName(), target.tag().objectId());
        if (!target.refs().isEmpty() || !target.tags().isEmpty() || target.scope() != Scope.SELECTED) {
            var actual = new GitBranchesReader(read, limit).catalog(target.context());
            var captured = actual.refs().subList(0, Math.min(actual.refs().size(), MAX_REFS));
            var tags = actual.tags().subList(0, Math.min(actual.tags().size(), MAX_REFS - captured.size()));
            boolean truncated = actual.truncated() || actual.refs().size() + actual.tags().size() > MAX_REFS;
            if (truncated != target.refsTruncated() || captured.size() != target.refs().size()
                || !tags.equals(target.tags()))
                throw GitReadContext.changed("Branch references changed; refresh history");
            for (int i = 0; i < captured.size(); i++) {
                var expected = target.refs().get(i); var value = captured.get(i);
                if (!expected.fullName().equals(value.fullName()) || !expected.objectId().equals(value.objectId()))
                    throw GitReadContext.changed("Branch references changed; refresh history");
            }
        }
    }
    void verify(CommitRequest request) throws IOException, InterruptedException {
        verify(request.target());
        if (!request.page().traversalVersion().equals(version(request.target()))) throw changed();
        boolean reachable;
        if (request.target().scope() != Scope.SELECTED) {
            var arguments = new ArrayList<>(List.of("rev-list", "--max-count=1", request.commit().objectId(), "--not"));
            arguments.addAll(request.target().roots()); arguments.add("--");
            var result = read.run(true, arguments.toArray(String[]::new));
            reachable = !request.target().roots().isEmpty() && result.exitCode() == 0 && result.stdout().length == 0;
        } else reachable = read.run(true, "merge-base", "--is-ancestor", request.commit().objectId(), request.target().objectId()).exitCode() == 0;
        if (!reachable)
            throw GitReadContext.changed("Commit is no longer available in this history; refresh history");
    }
    private static GitProcess.Failure changed() { return GitReadContext.changed("History boundaries changed; refresh history"); }
    private String version(Target target)throws IOException,InterruptedException {
        String original=read.historyVersion();if(!target.filters().active())return original;
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((original+"\0"+target.filters()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
}
