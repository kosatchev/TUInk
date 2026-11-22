package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.diff.jgit.JgitLineDiff;
import dev.tuink.diff.jgit.UnifiedTextDiff;
import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.project.git.RepositoryComparison.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Bounded text comparison over captured bytes. Conservative edits remain faithful delete/insert ranges. */
public final class UnifiedComparison {
    static final long WORK = 8_000_000;
    private UnifiedComparison() {}
    static Snapshot build(Request request, Version version, List<String> before, List<String> after,
        Source source, List<String> disk, BooleanSupplier cancelled) throws InterruptedException {
        check(cancelled);
        var provider = new JgitLineDiff();
        var edits = provider.compute(before, after, LineDiff.Algorithm.HISTOGRAM, WORK);
        check(cancelled);
        int[] mapping = new int[after.size()]; Arrays.fill(mapping, -1);
        if (source != null) {
            if (request.kind() == Kind.UNSTAGED) for (int i = 0; i < mapping.length; i++) mapping[i] = i;
            else {
                // Editor coordinates describe line text; disk authority still uses the original byte digest.
                var mappedAfter = after.stream().map(UnifiedTextDiff::plain).toList();
                var mappedDisk = disk.stream().map(UnifiedTextDiff::plain).toList();
                var toDisk = provider.compute(mappedAfter, mappedDisk, LineDiff.Algorithm.HISTOGRAM, WORK);
                int a = 0, b = 0;
                for (var edit : toDisk) {
                    while (a < edit.beforeStart() && b < edit.afterStart()) {
                        if (mappedAfter.get(a).equals(mappedDisk.get(b))) mapping[a] = b;
                        a++; b++;
                    }
                    a = edit.beforeEnd(); b = edit.afterEnd();
                }
                while (a < after.size() && b < disk.size()) {
                    if (mappedAfter.get(a).equals(mappedDisk.get(b))) mapping[a] = b;
                    a++; b++;
                }
            }
        }
        var entry = request.entry();
        var text = UnifiedTextDiff.render((request.kind() == Kind.STAGED ? "HEAD: " : "Index: ")
                + (request.kind() == Kind.STAGED && entry.originalPath() != null ? entry.originalPath() : entry.path()).label(),
            (request.kind() == Kind.STAGED ? "Index: " : "Working tree: ") + entry.path().label(), before, after, mapping, edits, cancelled);
        return new Snapshot(request, version, text.rows(), text.hunks(), source, text.detailLimited(), text.notice());
    }
    static TextComparison render(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, BooleanSupplier cancelled) throws InterruptedException {
        check(cancelled); int[] mapping = new int[after.size()]; Arrays.fill(mapping, -1);
        var edits = new JgitLineDiff().compute(before, after, LineDiff.Algorithm.HISTOGRAM, WORK);
        check(cancelled); return UnifiedTextDiff.render(beforeLabel, afterLabel, before, after, mapping, edits, cancelled);
    }
    private static void check(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
    }
}
