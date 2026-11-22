package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import java.io.IOException;

/** Bounded branch/tag catalog and pinned tree comparisons, independent of index, disk and buffers. */
final class GitBranchesReader {
    private static final String FORMAT = "%(refname)%00%(objectname)%00%(objecttype)%00%(symref)%00%(upstream)%00%(upstream:track)%00%(committerdate:iso-strict)%00%(subject)%00";
    private final GitReadContext read;
    private final int limit;
    GitBranchesReader(GitReadContext read, int limit) { this.read = read; this.limit = limit; }
    Catalog catalog(Request request) throws IOException, InterruptedException {
        read.verify(request.head());
        byte[] bytes = read.query(true, "for-each-ref", "--count=" + (limit + 1), "--sort=refname", "--format=" + FORMAT, "refs/heads/", "refs/remotes/");
        var catalog = GitBranchRecords.catalog(request, bytes, limit);
        byte[] tagBytes = read.query(true, "for-each-ref", "--count=" + (limit + 1), "--sort=refname",
            "--format=%(refname)%00%(objectname)%00%(objecttype)%00%(*objectname)%00%(*objecttype)%00", "refs/tags/");
        var cursor = new GitBranchRecords.Cursor(tagBytes);
        var tags = new java.util.ArrayList<Tag>(); int records = 0, omitted = catalog.omittedNonCommitRefs();
        while (cursor.more()) {
            String name = GitReadContext.utf8(cursor.field()), oid = GitBranchRecords.ascii(cursor.field());
            String type = GitBranchRecords.ascii(cursor.field()), peeled = GitBranchRecords.ascii(cursor.field());
            String peeledType = GitBranchRecords.ascii(cursor.field()); cursor.newline(); records++;
            if (!name.startsWith("refs/tags/") || !oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
                throw GitReadContext.invalid("Invalid tag reference");
            String commit = type.equals("commit") ? oid : type.equals("tag") && peeledType.equals("commit") ? peeled : "";
            if (type.equals("tag") && peeledType.equals("tag")) {
                var result = read.run(true, "rev-parse", "--verify", oid + "^{commit}");
                if (result.exitCode() == 0) commit = GitReadContext.utf8(result.stdout()).strip();
            }
            if (commit.isEmpty()) { omitted++; continue; }
            if (tags.size() < limit) tags.add(new Tag(name, name.substring(10), oid, commit));
        }
        read.verify(request.head());
        return new Catalog(request, catalog.refs(), tags, catalog.truncated() || records > limit, omitted);
    }
    Comparison compare(ComparisonRequest request) throws IOException, InterruptedException {
        verify(request);
        String current = request.context().head().objectId(), target = request.selected().objectId();
        if (current.isEmpty()) throw GitReadContext.invalid("Current branch has no commits; there is no comparison base");
        String base = current;
        if (request.mode() == Mode.MERGE_BASE) {
            var output = read.run(true, "merge-base", "--all", current, target);
            if (output.exitCode() == 1) throw GitReadContext.invalid("No common ancestor; use Between tips");
            if (output.exitCode() != 0) throw GitReadContext.invalid("Cannot determine a merge base");
            String[] bases = GitReadContext.utf8(output.stdout()).strip().split("\n");
            if (bases.length != 1) throw GitReadContext.invalid("More than one merge base; use Between tips");
            base = bases[0];
            if (!base.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid merge base");
        }
        var changes = GitTreeReader.changes(read, base, target, limit);
        var result = new Comparison(request, base, target, changes.changes(), changes.truncated());
        verify(request); return result;
    }
    FileDiff file(FileRequest request) throws IOException, InterruptedException {
        var comparison = request.comparison(); verify(comparison.request());
        var change = request.change();
        String left = (comparison.request().mode() == Mode.TIPS ? comparison.request().context().head().label() : "merge-base")
            + " @" + shortId(comparison.baseObject());
        String right = GitPath.display(comparison.request().selected().name()) + " @" + shortId(comparison.targetObject());
        TextComparison text = GitTreeReader.text(read, change, left, right);
        verify(comparison.request()); return new FileDiff(request, text);
    }
    private void verify(ComparisonRequest request) throws IOException, InterruptedException {
        read.verify(request.context().head()); read.verifyRef(request.selected().fullName(), request.selected().objectId());
    }
    private static String shortId(String oid) { return oid.substring(0, Math.min(12, oid.length())); }
}
