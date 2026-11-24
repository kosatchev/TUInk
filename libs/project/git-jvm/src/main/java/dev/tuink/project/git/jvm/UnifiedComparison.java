package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.diff.jgit.JgitLineDiff;
import dev.tuink.diff.jgit.UnifiedTextDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.project.git.RepositoryComparison.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Bounded text comparison over captured bytes. Conservative edits remain faithful delete/insert ranges. */
public final class UnifiedComparison {
    private UnifiedComparison() {}
    static Snapshot build(Request request, Version version, List<String> before, List<String> after,
        Source source, List<String> disk, BooleanSupplier cancelled) throws InterruptedException {
        check(cancelled);
        var provider = new JgitLineDiff();
        var edits = savedEdits(before, after);
        check(cancelled);
        int[] mapping = new int[after.size()]; Arrays.fill(mapping, -1);
        if (source != null) {
            if (request.kind() == Kind.UNSTAGED) for (int i = 0; i < mapping.length; i++) mapping[i] = i;
            else {
                // Editor coordinates describe line text; disk authority still uses the original byte digest.
                var mappedAfter = after.stream().map(UnifiedTextDiff::plain).toList();
                var mappedDisk = disk.stream().map(UnifiedTextDiff::plain).toList();
                var toDisk = provider.compareSaved(mappedAfter, mappedDisk).edits();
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
        var edits = savedEdits(before, after);
        check(cancelled); return UnifiedTextDiff.render(beforeLabel, afterLabel, before, after, mapping, edits, cancelled);
    }

    static List<LineEdit> savedEdits(List<String> before, List<String> after) {
        var aligned = new JgitLineDiff().compareSaved(before.stream().map(UnifiedTextDiff::plain).toList(),
            after.stream().map(UnifiedTextDiff::plain).toList()).edits();
        var edits = new ArrayList<LineEdit>();
        int oldLine = 0, newLine = 0;
        for (var edit : aligned) {
            addLineEndingEdits(edits, before, after, oldLine, newLine, edit.beforeStart());
            edits.add(edit);
            oldLine = edit.beforeEnd();
            newLine = edit.afterEnd();
        }
        addLineEndingEdits(edits, before, after, oldLine, newLine, before.size());
        return edits;
    }

    // The shared alignment compares text. Git Diff still exposes byte changes for patch operations.
    private static void addLineEndingEdits(List<LineEdit> edits, List<String> before, List<String> after,
                                           int oldLine, int newLine, int oldEnd) {
        while (oldLine < oldEnd) {
            if (before.get(oldLine).equals(after.get(newLine))) {
                oldLine++;
                newLine++;
                continue;
            }
            int oldStart = oldLine, newStart = newLine;
            do {
                oldLine++;
                newLine++;
            } while (oldLine < oldEnd && !before.get(oldLine).equals(after.get(newLine)));
            edits.add(new LineEdit(oldStart, oldLine, newStart, newLine));
        }
    }

    private static void check(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedException();
    }
}
