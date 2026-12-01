package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextEdit;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.document.WorkspaceEdit;
import dev.tuink.editor.session.document.WorkspaceEditResult;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotePatch;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** One revision-guarded metadata edit before a live note's normal Save protocol begins. */
final class NotesSavePolicy implements SaveWorkflow.PrepareSave {
    private static final int PREFIX_LIMIT = NoteDocument.MAX_FRONTMATTER_UNITS + 32;
    private final Thread owner = Thread.currentThread();
    private final Predicate<TuiDocumentSession> eligible;
    private final Function<TuiDocumentSession, Path> path;
    private final Consumer<String> notice;
    private final Supplier<Instant> clock;
    private final Map<DocumentId, Preparation> preparations = new HashMap<>();
    private Object intent;
    private Instant timestamp;
    private static final class Preparation {
        Work work;
        boolean done;
        String warning;
        Preparation(Work work) { this.work = work; }
        void complete(Prepared prepared) {
            warning = prepared.warning(); done = true;
            // The intent needs only its completion marker, not a closed note's immutable text root.
            work = null;
        }
    }
    private record Prepared(WorkspaceEdit edit, String warning) {}

    NotesSavePolicy(Predicate<TuiDocumentSession> eligible, Function<TuiDocumentSession, Path> path, Consumer<String> notice) {
        this(eligible, path, notice, Instant::now);
    }
    NotesSavePolicy(Predicate<TuiDocumentSession> eligible, Function<TuiDocumentSession, Path> path,
                    Consumer<String> notice, Supplier<Instant> clock) {
        this.eligible = Objects.requireNonNull(eligible); this.path = Objects.requireNonNull(path);
        this.notice = Objects.requireNonNull(notice); this.clock = Objects.requireNonNull(clock);
    }

    void beginIntent() { beginIntent(new Object()); }
    String warning(DocumentId documentId) {
        requireOwner();
        var preparation = preparations.get(documentId);
        return preparation == null ? null : preparation.warning;
    }
    void retainDocuments(java.util.Set<DocumentId> liveDocuments) { requireOwner(); preparations.keySet().retainAll(liveDocuments); }
    /** Replaying the same physical Save input must not discard its detached preparation. */
    void beginIntent(Object logicalIdentity) {
        requireOwner(); Objects.requireNonNull(logicalIdentity, "logicalIdentity");
        if (Objects.equals(intent, logicalIdentity)) return;
        intent = logicalIdentity; timestamp = null; preparations.clear();
    }

    @Override public void prepare(TuiDocumentSession session) throws IOException {
        requireOwner(); Objects.requireNonNull(session);
        if (intent == null) beginIntent();
        var document = session.document();
        if (!eligible.test(session) || !document.status().dirty()) return;
        Path sourcePath = path.apply(session);
        if (sourcePath == null) return;
        Preparation preparation = preparations.get(document.documentId());
        if (preparation != null && preparation.done) return;
        if (document.io().busy()) throw new IOException("Wait for the current document operation before saving the note");
        if (preparation == null) {
            if (timestamp == null) timestamp = Objects.requireNonNull(clock.get()).truncatedTo(ChronoUnit.MILLIS);
            preparation = new Preparation(new Work(document.snapshot(), sourcePath.getFileName().toString(), timestamp));
            preparations.put(document.documentId(), preparation);
        }
        Prepared prepared = preparation.work.prepared;
        if (prepared == null) throw new TextReadPendingException(preparation.work);
        if (document.snapshot().revision() != preparation.work.snapshot.revision())
            throw new IOException("Note changed while preparing its modified date; save again");
        if (prepared.warning() != null) {
            preparation.complete(prepared);
            notice.accept(prepared.warning());
            return;
        }
        if (!prepared.edit().edits().isEmpty()) {
            WorkspaceEditResult result = document.applyWorkspaceEdit(prepared.edit());
            if (!(result instanceof WorkspaceEditResult.Applied))
                throw new IOException("Cannot update the note's modified date; text was kept, save again");
        }
        preparation.complete(prepared);
    }

    private static final class Work implements PreparedTextRead {
        final DocumentSnapshot snapshot;
        final String filename;
        final Instant timestamp;
        volatile Prepared prepared;
        Work(DocumentSnapshot snapshot, String filename, Instant timestamp) {
            this.snapshot = snapshot; this.filename = filename; this.timestamp = timestamp;
        }
        @Override public void read(TextReadOperation operation) throws IOException {
            if (prepared != null) return;
            operation.checkCancelled();
            String prefix = prefix(snapshot, operation);
            NoteDocument note = NoteDocument.parse(prefix, filename);
            Prepared result;
            if (!note.editableMetadata()) {
                result = new Prepared(null, "Automatic modified date skipped: invalid or unsupported note frontmatter; raw Save remains available");
            } else {
                NotePatch patch;
                try { patch = note.patchModified(timestamp); }
                catch (IllegalStateException refused) {
                    operation.checkCancelled();
                    prepared = new Prepared(null, "Automatic modified date skipped: " + refused.getMessage() + "; raw Save remains available");
                    return;
                }
                var edits = new ArrayList<TextEdit>();
                for (NotePatch.Edit edit : patch.edits()) {
                    edits.add(new TextEdit(new TextRange(position(prefix, edit.start()), position(prefix, edit.end())), edit.text()));
                }
                result = new Prepared(new WorkspaceEdit(snapshot.documentId(), snapshot.revision(), edits), null);
            }
            operation.checkCancelled(); prepared = result;
        }
    }

    /** Reads just metadata through its closing delimiter; a plain body needs at most its first chunk. */
    private static String prefix(DocumentSnapshot snapshot, TextReadOperation operation) throws IOException {
        var text = new StringBuilder();
        for (int line = 0; line < snapshot.lineCount() && text.length() < PREFIX_LIMIT; line++) {
            operation.checkCancelled();
            int lineStart = text.length();
            boolean complete = false;
            try (var chunks = snapshot.source().openLineChunks(line, 4096, operation)) {
                while (chunks.next()) {
                    operation.checkCancelled();
                    CharSequence chunk = chunks.text();
                    int count = Math.min(chunk.length(), PREFIX_LIMIT - text.length());
                    if (count > 0 && count < chunk.length() && Character.isHighSurrogate(chunk.charAt(count - 1))) count--;
                    text.append(chunk, 0, count);
                    complete = count == chunk.length() && chunks.complete();
                    if (line == 0 && !couldBeDelimiter(text)) return text.toString();
                    if (count < chunk.length() || text.length() >= PREFIX_LIMIT) return text.toString();
                }
            }
            if (line == 0 && complete) {
                String first = text.toString();
                int bom = first.startsWith("\uFEFF") ? 1 : 0;
                if (!first.substring(bom).equals("---")) return first;
            }
            if (complete && line > 0 && text.substring(lineStart).equals("---")) {
                if (line < snapshot.lineCount() - 1) text.append('\n');
                return text.toString();
            }
            if (line < snapshot.lineCount() - 1) text.append('\n');
        }
        return text.toString();
    }
    private static boolean couldBeDelimiter(CharSequence text) {
        int start = text.length() > 0 && text.charAt(0) == '\uFEFF' ? 1 : 0;
        if (text.length() - start > 3) return false;
        for (int index = start; index < text.length(); index++) if (text.charAt(index) != '-') return false;
        return true;
    }
    private static TextPosition position(String text, int offset) {
        int line = 0, start = 0;
        for (int index = 0; index < offset; index++) {
            if (text.charAt(index) == '\n') { line++; start = index + 1; }
        }
        return new TextPosition(line, offset - start);
    }
    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Notes Save policy owner thread required");
    }
}
