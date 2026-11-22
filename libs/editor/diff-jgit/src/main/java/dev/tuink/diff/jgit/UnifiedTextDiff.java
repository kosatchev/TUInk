package dev.tuink.diff.jgit;

import dev.tuink.editor.diff.TextComparison;
import dev.tuink.editor.diff.TextComparison.Row;
import dev.tuink.editor.diff.LineEdit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Common hunk presentation for editor snapshots and repository versions. */
public final class UnifiedTextDiff {
    private static final long WORK = 8_000_000L;
    private UnifiedTextDiff() {}
    public static TextComparison renderEdits(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, List<LineEdit> edits, BooleanSupplier cancelled) throws InterruptedException {
        check(cancelled); int[] mapping = new int[after.size()]; Arrays.fill(mapping, -1);
        return render(beforeLabel, afterLabel, before, after, mapping, edits, cancelled, false);
    }
    public static TextComparison render(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, int[] mapping, List<LineEdit> edits, BooleanSupplier cancelled) throws InterruptedException {
        return render(beforeLabel, afterLabel, before, after, mapping, edits, cancelled, true);
    }
    public static TextComparison render(String beforeLabel, String afterLabel,
        List<String> before, List<String> after, int[] mapping, List<LineEdit> edits, BooleanSupplier cancelled,
        boolean estimateWork) throws InterruptedException {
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
        boolean limited = estimateWork && bound(before, after) > WORK;
        String notice = edits.isEmpty() ? "No text changes (file metadata may differ)" : limited ? "Diff detail may be coalesced by the work limit" : "";
        if (!notice.isEmpty()) rows.add(new Row('h', -1, -1, -1, notice));
        return new TextComparison(rows, hunks, limited, notice);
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
    public static String plain(String line) { return line.endsWith("\r\n") ? line.substring(0, line.length() - 2)
        : line.endsWith("\n") ? line.substring(0, line.length() - 1) : line; }
    private static void check(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
    }
}
