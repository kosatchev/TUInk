package dev.tuink.editor.document;

import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** Defensive imports and source-preserving immutable list adapters. Adapters never read a line at capture. */
public final class ImmutableLineSources {
    private static final ImmutableLineSource EMPTY = new InMemory(List.of());
    private ImmutableLineSources() {}

    public static ImmutableLineSource fromStrings(List<String> lines) {
        Objects.requireNonNull(lines, "lines");
        ImmutableLineSource retained = sourceOfStrings(lines);
        if (retained != null) return retained;
        if (lines.isEmpty()) return EMPTY;
        List<ImmutableText> imported = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null) throw new IllegalArgumentException("Source line must not be null");
            imported.add(requireLine(ImmutableText.of(line)));
        }
        return new InMemory(List.copyOf(imported));
    }

    public static ImmutableLineSource fromImmutableLines(List<? extends ImmutableText> lines) {
        Objects.requireNonNull(lines, "lines");
        ImmutableLineSource retained = sourceOfImmutableLines(lines);
        if (retained != null) return retained;
        if (lines.isEmpty()) return EMPTY;
        List<ImmutableText> copied = List.copyOf(lines);
        for (ImmutableText line : copied) requireLine(line);
        return new InMemory(copied);
    }

    /** Worker import retaining immutable Strings without allocating one additional text wrapper per line. */
    public static ImmutableLineSource fromStringBacked(List<String> lines) {
        Objects.requireNonNull(lines, "lines");
        ImmutableLineSource retained = sourceOfStrings(lines);
        if (retained != null) return retained;
        List<String> copied = List.copyOf(lines);
        long units = 0L;
        for (String line : copied) {
            Utf16Text.requireWellFormed(line, "Source line");
            if (line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("Source lines must contain well-formed logical text");
            }
            units = Math.addExact(units, line.length());
        }
        return copied.isEmpty() ? EMPTY : new StringMemory(copied, units);
    }

    /** Returns null for arbitrary lists; only this module's immutable adapters carry a source. */
    public static ImmutableLineSource sourceOfStrings(List<String> lines) {
        return lines instanceof Strings values ? values.source : null;
    }

    /** Returns null for arbitrary lists; caller-provided lists are never trusted by a marker alone. */
    public static ImmutableLineSource sourceOfImmutableLines(List<? extends ImmutableText> lines) {
        return lines instanceof Texts values ? values.source : null;
    }

    /** Source lookup for generic character-sequence consumers; unknown lists are never traversed. */
    public static ImmutableLineSource sourceOf(List<?> lines) {
        if (lines instanceof Strings values) return values.source;
        return lines instanceof Texts values ? values.source : null;
    }

    public static List<String> strings(ImmutableLineSource source) { return new Strings(requireSource(source)); }

    public static List<ImmutableText> immutableLines(ImmutableLineSource source) { return new Texts(requireSource(source)); }

    /** A constant-size view that retains its immutable backing root without reading any line. */
    public static ImmutableLineSource slice(ImmutableLineSource source, int fromIndex, int toIndex) {
        requireSource(source);
        Objects.checkFromToIndex(fromIndex, toIndex, source.lineCount());
        if (fromIndex == toIndex) return EMPTY;
        return fromIndex == 0 && toIndex == source.lineCount() ? source : new Slice(source, fromIndex, toIndex - fromIndex);
    }

    public static ImmutableText readLine(ImmutableLineSource source, int line, TextReadOperation operation)
        throws IOException {
        Objects.checkIndex(line, source.lineCount());
        return requireLine(source.readLine(line, operation));
    }

    /** Value equality for imported memory, stable-root identity for provider-backed sources. */
    public static boolean equalSources(ImmutableLineSource first, ImmutableLineSource second) {
        if (first == second) return true;
        if (first.lineCount() != second.lineCount()) return false;
        boolean memory = hasInMemoryValueSemantics(first), otherMemory = hasInMemoryValueSemantics(second);
        if (memory || otherMemory) {
            if (!memory || !otherMemory) return false;
            for (int index = 0; index < first.lineCount(); index++) {
                if (!get(first, index).equals(get(second, index))) return false;
            }
            return true;
        }
        return first.contentIdentity() == second.contentIdentity();
    }

    public static boolean equalStringLines(List<String> first, List<String> second) {
        ImmutableLineSource a = sourceOfStrings(first), b = sourceOfStrings(second);
        boolean provider = a != null && !hasInMemoryValueSemantics(a);
        boolean otherProvider = b != null && !hasInMemoryValueSemantics(b);
        return provider || otherProvider ? provider && otherProvider && equalSources(a, b) : first.equals(second);
    }

    public static boolean equalImmutableLines(List<ImmutableText> first, List<ImmutableText> second) {
        ImmutableLineSource a = sourceOfImmutableLines(first), b = sourceOfImmutableLines(second);
        boolean provider = a != null && !hasInMemoryValueSemantics(a);
        boolean otherProvider = b != null && !hasInMemoryValueSemantics(b);
        return provider || otherProvider ? provider && otherProvider && equalSources(a, b) : first.equals(second);
    }

    public static boolean isInMemory(ImmutableLineSource source) {
        while (source instanceof Slice slice) source = slice.source;
        return source instanceof InMemory || source instanceof StringMemory;
    }

    /**
     * Exact UTF-16 length for a resident line, or -1 for an unknown provider.
     * Reads only the requested stored value's length; it performs no I/O, text wrapping or
     * materialization. A source-wide average or aggregate hint is never a per-line length.
     */
    public static int residentLineLength(ImmutableLineSource source, int line) {
        Objects.requireNonNull(source, "source");
        Objects.checkIndex(line, source.lineCount());
        while (source instanceof Slice slice) {
            line += slice.offset;
            source = slice.source;
        }
        return source.residentLineLength(line);
    }

    static boolean hasInMemoryValueSemantics(ImmutableLineSource source) { return isInMemory(source); }

    private static ImmutableLineSource requireSource(ImmutableLineSource source) {
        Objects.requireNonNull(source, "source");
        if (source.lineCount() < 0) throw new IllegalArgumentException("Negative line count");
        Objects.requireNonNull(source.contentIdentity(), "source.contentIdentity()");
        return source;
    }

    private static ImmutableText get(ImmutableLineSource source, int line) {
        Objects.checkIndex(line, source.lineCount());
        return requireLine(source.lineText(line));
    }

    private static ImmutableText requireLine(ImmutableText line) {
        Objects.requireNonNull(line, "line");
        if (!line.isWellFormedUtf16() || line.containsLineSeparator()) {
            throw new IllegalArgumentException("Source lines must contain well-formed logical text");
        }
        return line;
    }

    private static final class InMemory implements ImmutableLineSource {
        private final List<ImmutableText> lines;
        private final long length;
        private final long bytes;

        private InMemory(List<ImmutableText> lines) {
            this.lines = lines;
            long length = 0L;
            for (ImmutableText line : lines) length = Math.addExact(length, line.length());
            this.length = length;
            this.bytes = Math.addExact(128L + 80L * lines.size(), Math.multiplyExact(2L, length));
        }

        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) { return lines.get(line); }
        @Override public int residentLineLength(int line) { return lines.get(line).length(); }
        @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation)
            throws IOException {
            TextChunkCursors.validate(this, line, maximum, operation);
            return TextChunkCursors.resident(lines.get(line), maximum, operation);
        }
        @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) {
            return TextLineCursors.resident(lines, first, count, operation);
        }
        @Override public long utf16Length() { return length; }
        @Override public long retainedBytes() { return bytes; }
    }

    private static final class StringMemory implements ImmutableLineSource {
        private final List<String> lines;
        private final long length;
        private StringMemory(List<String> lines, long length) { this.lines = lines; this.length = length; }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) { return ImmutableText.of(lines.get(line)); }
        @Override public int residentLineLength(int line) { return lines.get(line).length(); }
        @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation)
            throws IOException {
            TextChunkCursors.validate(this, line, maximum, operation);
            return TextChunkCursors.resident(lines.get(line), maximum, operation);
        }
        @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) {
            return TextLineCursors.resident(lines, first, count, operation);
        }
        @Override public long utf16Length() { return length; }
        @Override public long retainedBytes() { return Math.addExact(128L + 64L * lines.size(), Math.multiplyExact(2L, length)); }
    }

    private static final class Slice implements ImmutableLineSource {
        private final ImmutableLineSource source;
        private final int offset;
        private final int count;

        private Slice(ImmutableLineSource source, int offset, int count) {
            this.source = source;
            this.offset = offset;
            this.count = count;
        }

        @Override public int lineCount() { return count; }
        @Override public ImmutableText lineText(int line) { return source.lineText(offset + Objects.checkIndex(line, count)); }
        @Override public int residentLineLength(int line) {
            return ImmutableLineSources.residentLineLength(source, offset + Objects.checkIndex(line, count));
        }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            return source.readLine(offset + Objects.checkIndex(line, count), operation);
        }
        @Override public long retainedBytes() { return source.retainedBytes(); }
        @Override public long retainedContentBytes() { return source.retainedContentBytes(); }
        @Override public void releaseRebuildableCaches() { source.releaseRebuildableCaches(); }
        @Override public List<Span> spans() { return count == 0 ? List.of() : List.of(new Span(source, offset, count)); }
    }

    private abstract static class SourceList<T> extends AbstractList<T> implements RandomAccess {
        final ImmutableLineSource source;
        private SourceList(ImmutableLineSource source) { this.source = source; }
        @Override public final int size() { return source.lineCount(); }
        @Override public final T set(int index, T value) { throw new UnsupportedOperationException(); }
        @Override public final void add(int index, T value) { throw new UnsupportedOperationException(); }
        @Override public final boolean add(T value) { throw new UnsupportedOperationException(); }
        @Override public final boolean addAll(Collection<? extends T> values) { throw new UnsupportedOperationException(); }
        @Override public final boolean addAll(int index, Collection<? extends T> values) { throw new UnsupportedOperationException(); }
        @Override public final T remove(int index) { throw new UnsupportedOperationException(); }
        @Override public final boolean remove(Object value) { throw new UnsupportedOperationException(); }
        @Override public final void clear() { throw new UnsupportedOperationException(); }
        @Override public final boolean removeAll(Collection<?> values) { throw new UnsupportedOperationException(); }
        @Override public final boolean retainAll(Collection<?> values) { throw new UnsupportedOperationException(); }
        @Override public final boolean removeIf(Predicate<? super T> predicate) { throw new UnsupportedOperationException(); }
        @Override public final void replaceAll(UnaryOperator<T> operator) { throw new UnsupportedOperationException(); }
        @Override public final void sort(Comparator<? super T> comparator) { throw new UnsupportedOperationException(); }
        @Override protected final void removeRange(int fromIndex, int toIndex) { throw new UnsupportedOperationException(); }
    }

    private static final class Strings extends SourceList<String> {
        private Strings(ImmutableLineSource source) { super(source); }
        @Override public String get(int index) {
            return source instanceof StringMemory memory ? memory.lines.get(index) : ImmutableLineSources.get(source, index).toString();
        }
        @Override public List<String> subList(int fromIndex, int toIndex) { return strings(slice(source, fromIndex, toIndex)); }
        @Override public String toString() {
            return hasInMemoryValueSemantics(source) ? super.toString() : "ImmutableStringLines[size=" + size() + "]";
        }
    }

    private static final class Texts extends SourceList<ImmutableText> {
        private Texts(ImmutableLineSource source) { super(source); }
        @Override public ImmutableText get(int index) { return ImmutableLineSources.get(source, index); }
        @Override public List<ImmutableText> subList(int fromIndex, int toIndex) { return immutableLines(slice(source, fromIndex, toIndex)); }
        @Override public String toString() {
            return hasInMemoryValueSemantics(source) ? super.toString() : "ImmutableTextLines[size=" + size() + "]";
        }
    }
}
