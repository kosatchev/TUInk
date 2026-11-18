package dev.tuink.tui;

import dev.tuink.editor.document.*;
import java.io.IOException;
import java.nio.CharBuffer;
import java.util.Objects;

/** A lazy suffix of the last ready line; cursors retain the provider's bounded/borrowed reads. */
final class ExtendedPreviewSource implements PrefixLineSource {
    private final ImmutableLineSource source;
    private final String tail;
    private final int from, last;

    ExtendedPreviewSource(ImmutableLineSource source, String tail, int from) {
        this.source = source; this.tail = tail; this.from = from; last = source.lineCount() - 1;
        if (last < 0 || from < 0 || from >= tail.length()) throw new IllegalArgumentException("Missing preview overlap");
    }

    @Override public int lineCount() { return source.lineCount(); }
    @Override public int residentLineLength(int line) {
        int length = source.residentLineLength(line);
        return line != last || length < 0 ? length : Math.addExact(length, tail.length() - from);
    }
    @Override public long utf16Length() {
        long length = source.utf16Length();
        return length < 0 ? -1 : length + tail.length() - from;
    }
    @Override public ImmutableText lineText(int line) { return extend(line, source.lineText(line)); }
    @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
        return extend(line, source.readLine(line, operation));
    }
    private ImmutableText extend(int line, ImmutableText text) {
        return line == last ? text.replace(text.length(), text.length(), tail.substring(from)) : text;
    }

    @Override public LinePrefix readLinePrefix(int line, int maximum, TextReadOperation operation) throws IOException {
        if (maximum <= 0 || maximum == Integer.MAX_VALUE) throw new IllegalArgumentException("Unbounded preview prefix");
        var prefix = PreviewReadCache.readPrefix(source, line, maximum, operation);
        if (line != last || !prefix.complete()) return prefix;
        operation.checkCancelled();
        int end = (int) Math.min(tail.length(), from + Math.max(0L, (long) maximum - prefix.text().length()));
        if (end > from && end < tail.length() && Character.isHighSurrogate(tail.charAt(end - 1))) end++;
        var text = prefix.text();
        return new LinePrefix(text.replace(text.length(), text.length(), tail.substring(from, end)), end == tail.length());
    }

    @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) throws IOException {
        var cursor = source.openLineCursor(first, count, operation);
        return new TextLineCursor() {
            @Override public boolean next() throws IOException { return cursor.next(); }
            @Override public int lineNumber() { return cursor.lineNumber(); }
            @Override public CharSequence line() {
                return cursor.lineNumber() == last ? new JoinedText(cursor.line(), tail, from) : cursor.line();
            }
            @Override public void close() throws IOException { cursor.close(); }
        };
    }

    @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation) throws IOException {
        var chunks = source.openLineChunks(line, maximum, operation);
        if (line != last) return chunks;
        return new TextChunkCursor() {
            private boolean readingSource = true, sourceComplete, closed;
            private int prefixUnits, next = from, start = -1;
            private CharSequence text;
            private boolean complete;
            @Override public boolean next() throws IOException {
                if (closed) throw new IllegalStateException("Preview chunks are closed");
                operation.checkCancelled(); text = null; start = -1;
                if (readingSource && !sourceComplete && chunks.next()) {
                    start = chunks.startUtf16(); text = chunks.text();
                    prefixUnits = Math.addExact(start, text.length()); sourceComplete = chunks.complete();
                    complete = false;
                    if (text.length() > 0) return true;
                }
                if (readingSource) { readingSource = false; chunks.close(); }
                if (next == tail.length()) return false;
                int end = (int) Math.min(tail.length(), (long) next + maximum);
                if (end < tail.length() && Character.isHighSurrogate(tail.charAt(end - 1))) end++;
                start = Math.addExact(prefixUnits, next - from); text = CharBuffer.wrap(tail, next, end);
                next = end; complete = next == tail.length(); return true;
            }
            private void requireCurrent() {
                if (text == null) throw new IllegalStateException("Preview chunks have no current value");
            }
            @Override public int startUtf16() { requireCurrent(); return start; }
            @Override public CharSequence text() { requireCurrent(); return text; }
            @Override public boolean complete() { requireCurrent(); return complete; }
            @Override public void close() throws IOException {
                closed = true; text = null;
                if (readingSource) { readingSource = false; chunks.close(); }
            }
        };
    }

    private record JoinedText(CharSequence prefix, String tail, int from) implements CharSequence {
        @Override public int length() { return Math.addExact(prefix.length(), tail.length() - from); }
        @Override public char charAt(int index) {
            Objects.checkIndex(index, length());
            return index < prefix.length() ? prefix.charAt(index) : tail.charAt(from + index - prefix.length());
        }
        @Override public CharSequence subSequence(int start, int end) {
            Objects.checkFromToIndex(start, end, length()); return CharBuffer.wrap(this, start, end);
        }
        @Override public String toString() { return new StringBuilder(length()).append(prefix).append(tail, from, tail.length()).toString(); }
    }
}
