package dev.tuink.editor.document;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/** Default cursor adapters preserve specialized readers through persistent pieces and slices. */
final class TextLineCursors {
    private TextLineCursors() {}

    static TextLineCursor open(ImmutableLineSource source, int first, int count, TextReadOperation operation) {
        Objects.requireNonNull(operation, "operation");
        Objects.checkFromIndexSize(first, count, source.lineCount());
        if (count == 0) return direct(source, first, count, operation);
        List<ImmutableLineSource.Span> spans = source.spans();
        long lines = 0;
        for (var span : spans) lines += span.lineCount();
        if (lines != source.lineCount() || spans.size() == 1 && spans.get(0).source() == source)
            return direct(source, first, count, operation);
        return new Pieces(source, spans, first, count, operation);
    }

    static TextLineCursor resident(List<? extends CharSequence> lines, int first, int count,
        TextReadOperation operation) {
        Objects.requireNonNull(operation, "operation");
        Objects.checkFromIndexSize(first, count, lines.size());
        return new Base(first, count, operation) {
            @Override CharSequence read(int line) { return lines.get(line); }
        };
    }

    private static TextLineCursor direct(ImmutableLineSource source, int first, int count,
        TextReadOperation operation) {
        return new Base(first, count, operation) {
            @Override CharSequence read(int line) throws IOException { return source.readLine(line, operation); }
        };
    }

    private abstract static class Base implements TextLineCursor {
        final TextReadOperation operation;
        private final int end;
        private int next, current = -1;
        private CharSequence text;
        private boolean closed;

        Base(int first, int count, TextReadOperation operation) {
            this.next = first; this.end = first + count; this.operation = operation;
        }
        abstract CharSequence read(int line) throws IOException;
        @Override public boolean next() throws IOException {
            if (closed) throw new IllegalStateException("Text cursor is closed");
            text = null; current = -1;
            operation.checkCancelled();
            if (next == end) return false;
            text = read(next);
            operation.checkCancelled();
            current = next++;
            return true;
        }
        @Override public int lineNumber() { requireCurrent(); return current; }
        @Override public CharSequence line() { requireCurrent(); return text; }
        private void requireCurrent() {
            if (text == null) throw new IllegalStateException("Text cursor has no current line");
        }
        @Override public void close() { closed = true; text = null; current = -1; }
    }

    private static final class Pieces implements TextLineCursor {
        private final ImmutableLineSource owner;
        private final List<ImmutableLineSource.Span> spans;
        private final TextReadOperation operation;
        private int next, remaining, spanIndex, spanStart, activeRemaining, current = -1;
        private TextLineCursor active;
        private boolean closed;

        Pieces(ImmutableLineSource owner, List<ImmutableLineSource.Span> spans, int first, int count,
            TextReadOperation operation) {
            this.owner = owner; this.spans = spans; this.operation = operation;
            next = first; remaining = count;
        }

        @Override public boolean next() throws IOException {
            if (closed) throw new IllegalStateException("Text cursor is closed");
            current = -1;
            operation.checkCancelled();
            if (remaining == 0) { finishActive(); return false; }
            if (active == null || activeRemaining == 0) {
                finishActive();
                while (spanIndex < spans.size() && next >= spanStart + spans.get(spanIndex).lineCount())
                    spanStart += spans.get(spanIndex++).lineCount();
                if (spanIndex == spans.size()) throw new IOException("Immutable source has inconsistent spans");
                var span = spans.get(spanIndex);
                int offset = next - spanStart;
                int count = Math.min(remaining, span.lineCount() - offset);
                int first = span.firstLine() + offset;
                // A source's own span is its default opaque representation, not a recursive piece.
                active = span.source() == owner ? direct(owner, first, count, operation)
                    : span.source().openLineCursor(first, count, operation);
                activeRemaining = count;
            }
            if (!active.next()) throw new IOException("Immutable source cursor ended before its declared range");
            activeRemaining--; current = next++; remaining--;
            return true;
        }
        @Override public int lineNumber() { requireCurrent(); return current; }
        @Override public CharSequence line() { requireCurrent(); return active.line(); }
        private void requireCurrent() {
            if (current < 0) throw new IllegalStateException("Text cursor has no current line");
        }
        private void closeActive() throws IOException {
            if (active != null) { TextLineCursor old = active; active = null; old.close(); }
            activeRemaining = 0;
        }
        private void finishActive() throws IOException {
            if (active != null && (activeRemaining != 0 || active.next()))
                throw new IOException("Immutable source cursor exceeded its declared range");
            closeActive();
        }
        @Override public void close() throws IOException {
            if (closed) return;
            closed = true; current = -1; closeActive();
        }
    }
}
