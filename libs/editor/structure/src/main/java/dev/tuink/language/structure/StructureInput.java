package dev.tuink.language.structure;

import dev.tuink.editor.document.*;
import java.io.IOException;
import java.util.ArrayList;

/** Admission happens before a parser tree is allocated. No partial input may authorize an edit. */
final class StructureInput {
    static final int MAX_UNITS = 2_000_000, MAX_LINE = 65_536, MAX_LINES = 100_000,
        MAX_NODES = 100_000, MAX_DEPTH = 96;
    static final class Limit extends IOException { Limit(String message) { super(message); } }
    static final class Unsupported extends IOException { Unsupported(String message) { super(message); } }
    static final class Invalid extends IOException { Invalid(String message, Throwable cause) { super(message, cause); } }
    record Captured(DocumentSnapshot snapshot, boolean limited) {}
    static Captured capture(DocumentView view, TextReadOperation operation, boolean prefix) throws IOException {
        var lines = new ArrayList<ImmutableText>();
        int units = 0;
        boolean limited = false;
        for (int row = 0; row < view.lineCount(); row++) {
            operation.checkCancelled();
            if (row >= MAX_LINES) {
                if (!prefix) throw new Limit("Complete structure analysis exceeds the 100K line limit");
                limited = true; break;
            }
            CharSequence line;
            try { line = view.lineText(row); }
            catch (java.io.UncheckedIOException failure) { throw failure.getCause(); }
            if (line.length() > MAX_LINE || line.length() + 1L > MAX_UNITS - units) {
                if (!prefix) throw new Limit("Complete structure analysis exceeds the 2M text / 64K line limit on line " + (row + 1));
                limited = true; break;
            }
            units += line.length() + 1;
            lines.add(ImmutableText.of(line));
        }
        if (lines.isEmpty()) lines.add(ImmutableText.of(""));
        return new Captured(DocumentSnapshot.fromImmutableLines(view.documentId(), view.revision(), lines), limited);
    }
    static DocumentSnapshot capture(ImmutableLineSource source, TextReadOperation operation) throws IOException {
        var snapshot = DocumentSnapshot.fromSource(new DocumentId("indentation-analysis"), 0, source);
        return capture(snapshot.forRead(operation), operation, false).snapshot();
    }
    static int prefix(DocumentSnapshot source, int row) {
        var text = source.lineText(row); int at = 0;
        while (at < text.length() && text.charAt(at) == ' ') at++;
        return at;
    }
    private StructureInput() {}
}
