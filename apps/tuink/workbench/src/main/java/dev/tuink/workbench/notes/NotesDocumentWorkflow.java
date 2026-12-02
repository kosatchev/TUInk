package dev.tuink.workbench.notes;

import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextEdit;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.WorkspaceEdit;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.notes.NotePatch;
import dev.tuink.notes.NotesSearch;
import java.io.IOException;
import java.util.function.UnaryOperator;

/** Exact immutable Notes reads, revision-bound metadata edits and validated search navigation. */
public final class NotesDocumentWorkflow {
    public static final int MAX_TEXT = 32 * 1024 * 1024;
    private NotesDocumentWorkflow() {}
    public record PreparedEdit(NoteDocument parsed, WorkspaceEdit edit) {}
    @FunctionalInterface public interface RangeMatcher { boolean matches(CharSequence line, int start, int end); }
    public static PreparedEdit prepareEdit(DocumentSnapshot snapshot, String filename,
        UnaryOperator<NoteMetadata> change, TextReadOperation operation) throws IOException {
        var parsed = read(snapshot, filename, operation);
        if (!parsed.editableMetadata()) throw new IOException("Correct the YAML frontmatter in Source before changing properties");
        var patch = parsed.patch(change.apply(parsed.metadata()));
        return new PreparedEdit(NoteDocument.parse(patch.applyTo(parsed.raw()), filename), workspace(snapshot, parsed.raw(), patch));
    }
    public static TextRange matchRange(NoteDocument parsed, NotesSearch.Hit hit, RangeMatcher matcher) throws IOException {
        String projection = hit.kind() == NotesSearch.Kind.TITLE ? parsed.effectiveTitle() : parsed.raw();
        int first = hit.lineStart();
        if (first < 0) {
            first = Math.min(hit.start(), projection.length());
            while (first > 0 && projection.charAt(first - 1) != '\n' && projection.charAt(first - 1) != '\r') first--;
        }
        int last = first;
        while (last < projection.length() && projection.charAt(last) != '\n' && projection.charAt(last) != '\r') last++;
        if (hit.kind() == NotesSearch.Kind.BODY && hit.start() < parsed.bodyStart()
            || first > projection.length() || first > hit.start() || hit.end() > last
            || first > 0 && projection.charAt(first - 1) != '\n' && projection.charAt(first - 1) != '\r'
            || !matcher.matches(projection.subSequence(first, last), hit.start() - first, hit.end() - first))
            throw new IOException("The note no longer contains this match");
        int start = hit.kind() == NotesSearch.Kind.TITLE ? parsed.bodyStart() : hit.start();
        int end = hit.kind() == NotesSearch.Kind.TITLE ? start : hit.end();
        return new TextRange(position(parsed.raw(), start), position(parsed.raw(), end));
    }
    public static WorkspaceEdit workspace(DocumentSnapshot snapshot, String raw, NotePatch patch) {
        var edits = patch.edits().stream().map(edit -> new TextEdit(new TextRange(position(raw, edit.start()), position(raw, edit.end())), edit.text())).toList();
        return new WorkspaceEdit(snapshot.documentId(), snapshot.revision(), edits);
    }
    public static TextPosition position(String raw, int offset) {
        if (offset < 0 || offset > raw.length()) throw new IllegalArgumentException("Invalid raw note offset");
        int line = 0, start = 0;
        for (int index = 0; index < offset; index++) if (raw.charAt(index) == '\n') { line++; start = index + 1; }
        return new TextPosition(line, offset - start);
    }
    public static NoteDocument read(DocumentSnapshot snapshot, String filename, TextReadOperation operation) throws IOException {
        StringBuilder raw = new StringBuilder(); var source = snapshot.source();
        long known = source.utf16Length();
        if (known >= 0 && known > MAX_TEXT - (source.lineCount() - 1L)) throw new IOException("Note exceeds the metadata read limit");
        for (int line = 0; line < source.lineCount(); line++) {
            operation.checkCancelled();
            if (line != 0) {
                if (raw.length() == MAX_TEXT) throw new IOException("Note exceeds the metadata read limit");
                raw.append('\n');
            }
            try (var chunks = source.openLineChunks(line, 16 * 1024, operation)) {
                while (chunks.next()) {
                    operation.checkCancelled();
                    CharSequence text = chunks.text();
                    if (text.length() > MAX_TEXT - raw.length()) throw new IOException("Note exceeds the metadata read limit");
                    raw.append(text);
                }
            }
        }
        operation.checkCancelled();
        return NoteDocument.parse(raw.toString(), filename);
    }}
