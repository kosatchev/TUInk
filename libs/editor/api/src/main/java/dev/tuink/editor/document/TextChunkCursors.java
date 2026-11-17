package dev.tuink.editor.document;

import java.io.IOException;
import java.util.Objects;

/** Default adapters preserve specialized readers through immutable slices and pieces. */
final class TextChunkCursors {
    private TextChunkCursors() {}

    static TextChunkCursor open(ImmutableLineSource source, int line, int maximum, TextReadOperation operation)
        throws IOException {
        validate(source, line, maximum, operation);
        var spans = source.spans();
        long total = 0;
        for (var span : spans) total += span.lineCount();
        if (total == source.lineCount()) {
            int before = 0;
            for (var span : spans) {
                if (line - before < span.lineCount()) {
                    if (span.source() != source)
                        return span.source().openLineChunks(span.firstLine() + line - before, maximum, operation);
                    break;
                }
                before += span.lineCount();
            }
        }
        return resident(source.readLine(line, operation), maximum, operation);
    }

    static void validate(ImmutableLineSource source, int line, int maximum, TextReadOperation operation)
        throws IOException {
        Objects.requireNonNull(operation, "operation").checkCancelled();
        Objects.checkIndex(line, source.lineCount());
        if (maximum <= 0 || maximum == Integer.MAX_VALUE)
            throw new IllegalArgumentException("A chunk must allow a bounded number of text units");
    }

    static TextChunkCursor resident(CharSequence text, int maximum, TextReadOperation operation) {
        return new Resident(text, maximum, operation);
    }

    private static final class Resident implements TextChunkCursor {
        private final View view = new View();
        private final int maximum;
        private final TextReadOperation operation;
        private CharSequence value;
        private int next, current = -1;
        private boolean done, closed;
        Resident(CharSequence value, int maximum, TextReadOperation operation) {
            this.value = value; this.maximum = maximum; this.operation = operation;
        }
        @Override public boolean next() throws IOException {
            if (closed) throw new IllegalStateException("Text chunks are closed");
            current = -1;
            operation.checkCancelled();
            if (done) { view.source = null; value = null; return false; }
            int end = (int) Math.min(value.length(), (long) next + maximum);
            if (end < value.length() && end > next && Character.isHighSurrogate(value.charAt(end - 1))) end++;
            current = next; view.source = value; view.start = next; view.length = end - next;
            next = end; done = end == value.length();
            return true;
        }
        private void requireCurrent() {
            if (current < 0) throw new IllegalStateException("Text chunks have no current chunk");
        }
        @Override public int startUtf16() { requireCurrent(); return current; }
        @Override public CharSequence text() { requireCurrent(); return view; }
        @Override public boolean complete() { requireCurrent(); return done; }
        @Override public void close() { closed = true; current = -1; view.source = value = null; }
    }

    private static final class View implements CharSequence {
        private CharSequence source;
        private int start, length;
        @Override public int length() { return length; }
        @Override public char charAt(int index) { return source.charAt(start + Objects.checkIndex(index, length)); }
        @Override public CharSequence subSequence(int from, int end) {
            Objects.checkFromToIndex(from, end, length);
            return source.subSequence(start + from, start + end);
        }
        @Override public String toString() { return source.subSequence(start, start + length).toString(); }
    }
}
