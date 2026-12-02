package dev.tuink.workbench.markdown;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.markdown.MarkdownDocument;
import dev.tuink.markdown.MarkdownParser;
import dev.tuink.markdown.ParseLimits;
import dev.tuink.notes.NoteDocument;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Bounded semantic preparation and shared model retention, independent of layout and input. */
public final class MarkdownSemanticService implements AutoCloseable {
    public interface Retention extends AutoCloseable { @Override void close(); }
    public static class Refused extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        public Refused(String message) { super(message); }
    }
    private record Key(DocumentId document, long revision, boolean bodyOnly) {}
    private record CachedModel(MarkdownDocument document, Retention retention) {}
    private final MarkdownParser parser;
    private final Function<MarkdownDocument, Retention> memory;
    private final BooleanSupplier cancelled;
    private final Map<Key, CachedModel> models = new LinkedHashMap<>(4, .75f, true);
    private volatile boolean closed;
    public MarkdownSemanticService(MarkdownParser parser, Function<MarkdownDocument, Retention> memory, BooleanSupplier cancelled) {
        this.parser = Objects.requireNonNull(parser); this.memory = Objects.requireNonNull(memory);
        this.cancelled = Objects.requireNonNull(cancelled);
    }
    public MarkdownDocument model(DocumentSnapshot snapshot, boolean bodyOnly) {
        var key = new Key(snapshot.documentId(), snapshot.revision(), bodyOnly);
        synchronized (this) {
            checkRunning();
            var cached = models.get(key); if (cached != null) return cached.document();
        }
        var readable = readableSnapshot(snapshot);
        var document = parser.parse(bodyOnly ? notesBody(readable) : readable, ParseLimits.DEFAULT,
            () -> cancelled.getAsBoolean() || Thread.currentThread().isInterrupted());
        synchronized (this) {
            checkRunning();
            var cached = models.get(key); if (cached != null) return cached.document();
            Retention retention;
            try { retention = memory.apply(document); }
            catch (Refused refused) { clear(); retention = memory.apply(document); }
            models.put(key, new CachedModel(document, retention));
            while (models.size() > 2) evictOldest();
        }
        return document;
    }
    public synchronized int cachedModelCount() { return models.size(); }
    public synchronized void clear() { while (!models.isEmpty()) evictOldest(); }
    private void evictOldest() {
        var iterator = models.entrySet().iterator();
        var entry = iterator.next().getValue(); iterator.remove(); entry.retention().close();
    }
    @Override public synchronized void close() { closed = true; clear(); }
    /** Only the parser input changes. Equal-length blanks preserve every full-Source line, column and UTF-16 offset. */
    private DocumentSnapshot notesBody(DocumentSnapshot snapshot) {
        ImmutableText first = snapshot.lineText(0);
        if (!(first.length() == 3 && first.toString().equals("---")
            || first.length() == 4 && first.toString().equals("\uFEFF---"))) return snapshot;
        var prefix = new StringBuilder(); int closing = -1;
        // The parser's own limit excludes the first delimiter; leave only that small delimiter overhead here.
        int maximum = NoteDocument.MAX_FRONTMATTER_UNITS + 16;
        for (int line = 0; line < snapshot.lineCount(); line++) {
            checkRunning();
            ImmutableText text = snapshot.lineText(line);
            if ((long) prefix.length() + text.length() + 1 > maximum) return snapshot;
            prefix.append(text);
            if (line + 1 < snapshot.lineCount()) prefix.append('\n');
            if (line > 0 && text.length() == 3 && text.toString().equals("---")) { closing = line; break; }
        }
        if (closing < 0) return snapshot;
        NoteDocument note = NoteDocument.parse(prefix.toString(), "preview.md");
        if (!note.editableMetadata() || note.frontmatterRange().isEmpty()) return snapshot;
        var blanks = new ArrayList<ImmutableText>(closing + 1);
        for (int line = 0; line <= closing; line++) {
            checkRunning();
            blanks.add(ImmutableText.of(" ".repeat(snapshot.lineText(line).length())));
        }
        List<ImmutableText> masked = List.copyOf(blanks);
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return snapshot.lineCount(); }
            @Override public ImmutableText lineText(int line) {
                return line < masked.size() ? masked.get(line) : snapshot.lineText(line);
            }
            @Override public int residentLineLength(int line) { return lineText(line).length(); }
            @Override public long utf16Length() { return snapshot.source().utf16Length(); }
        };
        return DocumentSnapshot.fromSource(snapshot.documentId(), snapshot.revision(), source);
    }

    /** The parser's snapshot port remains resident; only this worker may load its bounded input. */
    private DocumentSnapshot readableSnapshot(DocumentSnapshot snapshot) {
        if (dev.tuink.editor.document.ImmutableLineSources.isInMemory(snapshot.source())) return snapshot;
        if (snapshot.lineCount() - 1L > ParseLimits.DEFAULT.maxCodeUnits())
            throw new Refused("Markdown preview input exceeds its size budget");
        var operation = new dev.tuink.editor.document.TextReadOperation() {
            @Override public boolean cancelled() { return cancelled.getAsBoolean() || Thread.currentThread().isInterrupted(); }
            @Override public void checkCancelled() throws java.io.InterruptedIOException {
                if (cancelled()) throw new java.io.InterruptedIOException("Preview cancelled");
            }
        };
        var lines = new ArrayList<dev.tuink.editor.document.ImmutableText>(snapshot.lineCount());
        long units = snapshot.lineCount() - 1L;
        try {
            for (int line = 0; line < snapshot.lineCount(); line++) {
                operation.checkCancelled();
                var text = dev.tuink.editor.document.ImmutableLineSources.readLine(snapshot.source(), line, operation);
                units += text.length();
                if (units > ParseLimits.DEFAULT.maxCodeUnits())
                    throw new Refused("Markdown preview input exceeds its size budget");
                lines.add(text);
            }
            return DocumentSnapshot.fromImmutableLines(snapshot.documentId(), snapshot.revision(), lines);
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }
    private void checkRunning() {
        if (closed || cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException("Preview cancelled");
    }
}
