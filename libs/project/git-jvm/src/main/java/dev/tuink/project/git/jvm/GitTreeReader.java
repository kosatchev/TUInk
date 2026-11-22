package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Shared bounded raw-tree and blob comparison for branches and individual commits. */
final class GitTreeReader {
    static GitBranchRecords.Changes changes(GitReadContext read, String base, String target, int limit) throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of("diff-tree", "-r", "--no-commit-id", "--raw", "-z", "--no-abbrev", "--no-relative",
            "--no-ext-diff", "--no-textconv", "--ignore-submodules=none", "--find-renames=50%", "-l1000"));
        if (base.isEmpty()) args.add("--root"); else args.add(base);
        args.add(target);
        return GitBranchRecords.changes(read.query(true, args.toArray(String[]::new)), limit);
    }
    static TextComparison text(GitReadContext read, RepositoryBranches.Change change, String before, String after) throws IOException, InterruptedException {
        String left = before + ": " + (change.beforePath() == null ? "∅" : change.beforePath().label()) + " [" + change.beforeMode() + "]";
        String right = after + ": " + (change.afterPath() == null ? "∅" : change.afterPath().label()) + " [" + change.afterMode() + "]";
        if (change.beforeMode().equals("160000") || change.afterMode().equals("160000")
            || change.beforeMode().equals("040000") || change.afterMode().equals("040000"))
            return summary(left, right, "Non-blob entry: " + change.beforeObject() + " → " + change.afterObject());
        var beforeLines = GitComparison.lines(read.blob(change.beforeObject()));
        var afterLines = GitComparison.lines(read.blob(change.afterObject()));
        return beforeLines == null || afterLines == null ? summary(left, right, "Binary or non-UTF-8 content: text comparison is unavailable")
            : UnifiedComparison.render(left, right, beforeLines, afterLines, read.cancelled);
    }
    private static TextComparison summary(String left, String right, String notice) {
        return new TextComparison(List.of(new TextComparison.Row('h', -1, -1, -1, "--- " + left),
            new TextComparison.Row('h', -1, -1, -1, "+++ " + right), new TextComparison.Row('h', -1, -1, -1, notice)), List.of(), false, notice);
    }
}
