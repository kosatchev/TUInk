package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Exact line splicing over captured UTF-8 bytes. Display text is never a serialization input. */
final class GitPatch {
    record Content(byte[] bytes, String mode, boolean exists, GitStage.Validator validate) {}
    static Content prepare(GitProcess process, long timeout, RepositoryPatch.Request request, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        var snapshot = request.snapshot();
        boolean stage = request.action() == RepositoryPatch.Action.STAGE;
        if (stage != (snapshot.request().kind() == RepositoryComparison.Kind.UNSTAGED) && request.action() != RepositoryPatch.Action.RESTORE
                || request.action() == RepositoryPatch.Action.RESTORE && snapshot.request().kind() != RepositoryComparison.Kind.UNSTAGED)
            throw GitReadContext.invalid("Select the matching Index or Working tree comparison");
        var comparison = new GitComparison(process, timeout, snapshot.request(), cancelled);
        var exact = comparison.exact(snapshot);
        boolean leftBom = bom(exact.before()), rightBom = bom(exact.after());
        if (exact.beforeExists() && exact.afterExists() && leftBom != rightBom)
            throw GitReadContext.invalid("A BOM change requires the whole-file action");
        List<String> before = lines(exact.before(), leftBom), after = lines(exact.after(), rightBom);
        var remove = new BitSet(before.size()); var add = new BitSet(after.size());
        for (int row : request.rows()) {
            var line = snapshot.rows().get(row);
            if (line.marker() == '-') {
                if (line.before() < 0 || line.before() >= before.size()) throw GitReadContext.invalid("Invalid original line coordinate");
                remove.set(line.before());
            } else if (line.marker() == '+') {
                if (line.after() < 0 || line.after() >= after.size()) throw GitReadContext.invalid("Invalid new line coordinate");
                add.set(line.after());
            } else if (line.marker() != ' ') throw GitReadContext.invalid("Select text lines within one file; headers and empty panes cannot be patched");
        }
        if (remove.isEmpty() && add.isEmpty()) throw GitReadContext.invalid("The selection contains no changed lines");
        var edits = UnifiedComparison.savedEdits(before, after);
        var result = new ArrayList<String>(); int cursor = 0;
        for (var edit : edits) {
            while (cursor < edit.beforeStart()) result.add(before.get(cursor++));
            for (int i = edit.beforeStart(); i < edit.beforeEnd(); i++) if (stage != remove.get(i)) result.add(before.get(i));
            for (int i = edit.afterStart(); i < edit.afterEnd(); i++) if (stage == add.get(i)) result.add(after.get(i));
            cursor = edit.beforeEnd();
        }
        while (cursor < before.size()) result.add(before.get(cursor++));
        for (int i = 0; i + 1 < result.size(); i++) if (!result.get(i).endsWith("\n"))
            throw GitReadContext.invalid("This partial selection would join lines at EOF; select the complete replacement");
        boolean exists = !result.isEmpty() || (stage ? exact.beforeExists() || exact.afterExists() : exact.beforeExists());
        if (stage && !exact.afterExists() && result.isEmpty()) exists = false;
        boolean outputBom = exact.beforeExists() ? leftBom : rightBom;
        byte[] bytes = ((outputBom && exists ? "\ufeff" : "") + String.join("", result)).getBytes(StandardCharsets.UTF_8);
        String mode = exact.afterMode().isEmpty() ? exact.beforeMode() : exact.afterMode();
        return new Content(bytes, mode, exists, () -> comparison.validateExact(snapshot, exact.conversions()));
    }
    private static boolean bom(byte[] bytes) { return bytes.length >= 3 && bytes[0] == (byte)0xef && bytes[1] == (byte)0xbb && bytes[2] == (byte)0xbf; }
    private static List<String> lines(byte[] bytes, boolean bom) {
        String text = new String(bytes, bom ? 3 : 0, bytes.length - (bom ? 3 : 0), StandardCharsets.UTF_8);
        var lines = new ArrayList<String>(); int start = 0;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') { lines.add(text.substring(start, i + 1)); start = i + 1; }
        if (start < text.length()) lines.add(text.substring(start));
        return lines;
    }
}
