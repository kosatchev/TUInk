package dev.tuink.project.git.jvm;

import dev.tuink.diff.jgit.JgitLineDiff;
import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.project.git.RepositoryComparison.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Bounded text comparison over captured bytes. Conservative edits remain faithful delete/insert ranges. */
final class UnifiedComparison {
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
                var mappedAfter = after.stream().map(UnifiedComparison::plain).toList();
                var mappedDisk = disk.stream().map(UnifiedComparison::plain).toList();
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
        var text = render((request.kind() == Kind.STAGED ? "HEAD: " : "Index: ")
                + (request.kind() == Kind.STAGED && entry.originalPath() != null ? entry.originalPath() : entry.path()).label(),
            (request.kind() == Kind.STAGED ? "Index: " : "Working tree: ") + entry.path().label(), before, after, mapping, edits, cancelled);
        return new Snapshot(request, version, text.rows(), text.hunks(), source, text.detailLimited(), text.notice());
    }
    static dev.tuink.project.git.RepositoryDiff.Text render(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, BooleanSupplier cancelled) throws InterruptedException {
        check(cancelled); int[] mapping = new int[after.size()]; Arrays.fill(mapping, -1);
        var edits = new JgitLineDiff().compute(before, after, LineDiff.Algorithm.HISTOGRAM, WORK);
        check(cancelled); return render(beforeLabel, afterLabel, before, after, mapping, edits, cancelled);
    }
    private static dev.tuink.project.git.RepositoryDiff.Text render(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, int[] mapping, List<LineEdit> edits, BooleanSupplier cancelled) throws InterruptedException {
        var rows = new ArrayList<Row>(); var hunks = new ArrayList<Integer>();
        rows.add(new Row('h', -1, -1, -1, "--- " + beforeLabel));
        rows.add(new Row('h', -1, -1, -1, "+++ " + afterLabel));
        for (int first = 0; first < edits.size();) {
            int last = first;
            while (last + 1 < edits.size() && edits.get(last + 1).beforeStart() - edits.get(last).beforeEnd() <= 6) last++;
            var start = edits.get(first); var end = edits.get(last);
            int prefix = Math.min(3, Math.min(start.beforeStart(), start.afterStart()));
            int suffix = Math.min(3, Math.min(before.size() - end.beforeEnd(), after.size() - end.afterEnd()));
            int a = start.beforeStart() - prefix, b = start.afterStart() - prefix;
            int aEnd = end.beforeEnd() + suffix, bEnd = end.afterEnd() + suffix;
            hunks.add(rows.size());
            rows.add(new Row('@', -1, -1, -1, "@@ -" + coordinate(a, aEnd - a) + " +" + coordinate(b, bEnd - b) + " @@"));
            for (int i = first; i <= last; i++) {
                check(cancelled); LineEdit edit = edits.get(i);
                while (a < edit.beforeStart() && b < edit.afterStart()) {
                    add(rows, ' ', a, b, mapping[b], after.get(b)); a++; b++;
                }
                int anchor = b < mapping.length ? mapping[b] : -1;
                while (a < edit.beforeEnd()) { add(rows, '-', a, -1, anchor, before.get(a)); a++; }
                while (b < edit.afterEnd()) { add(rows, '+', -1, b, mapping[b], after.get(b)); b++; }
            }
            while (a < aEnd && b < bEnd) { add(rows, ' ', a, b, mapping[b], after.get(b)); a++; b++; }
            first = last + 1;
        }
        boolean limited = bound(before, after) > WORK;
        String notice = edits.isEmpty() ? "No text changes (file metadata may differ)" : limited ? "Diff detail may be coalesced by the work limit" : "";
        if (!notice.isEmpty()) rows.add(new Row('h', -1, -1, -1, notice));
        return new dev.tuink.project.git.RepositoryDiff.Text(rows, hunks, limited, notice);
    }
    private static long bound(List<String> a, List<String> b) {
        long span = (long) a.size() + b.size(), chars = 0;
        for (var line : a) chars += line.length() + 1L;
        for (var line : b) chars += line.length() + 1L;
        return span * span + chars * Math.max(1, span);
    }
    private static String coordinate(int first, int count) { return (count == 0 ? first : first + 1) + "," + count; }
    private static void add(List<Row> rows, char marker, int before, int after, int source, String text) {
        rows.add(new Row(marker, before, after, source, plain(text)));
        if (!text.endsWith("\n")) rows.add(new Row('h', -1, -1, -1, "\\ No newline at end of file"));
    }
    static String plain(String line) { return line.endsWith("\r\n") ? line.substring(0, line.length() - 2)
        : line.endsWith("\n") ? line.substring(0, line.length() - 1) : line; }
    private static void check(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
    }
}
