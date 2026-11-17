package dev.tuink.editor.document;

import java.io.IOException;
import java.util.Objects;
import java.util.List;

/**
 * Validated logical lines of one immutable text revision, safe to retain on other threads.
 * Implementations retain no live editor or view. Their count and text never change; backing bytes
 * must remain exact even when the original resource changes or a newer revision is saved.
 *
 * <p>{@link #lineText(int)} must not perform storage I/O or wait for a worker. A nonresident range
 * throws {@link TextReadPendingException}; the host prepares its work before retrying. Providers
 * validate every line before publication, including well-formed UTF-16 and absent CR/LF characters.
 * An empty source is permitted for slices; a document itself must contain at least one line.</p>
 */
public interface ImmutableLineSource {
    int lineCount();

    ImmutableText lineText(int line);

    /**
     * Exact UTF-16 length of an already resident logical line, or -1 when unavailable.
     * This hint must perform no I/O, text import, validation or materialization.
     */
    default int residentLineLength(int line) {
        Objects.checkIndex(line, lineCount());
        return -1;
    }

    /** Explicit blocking access for detached search, save, recovery and format workers. */
    default ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation");
        Objects.checkIndex(line, lineCount());
        while (true) {
            operation.checkCancelled();
            try {
                ImmutableText text = lineText(line);
                operation.checkCancelled();
                return text;
            } catch (TextReadPendingException pending) {
                pending.work().read(operation);
            }
        }
    }

    /**
     * Explicit worker-only sequential access. Optimized providers may lend reusable character
     * buffers, so the current line must be consumed before the cursor advances. The default
     * preserves specialized readers through unchanged spans and falls back to readLine.
     */
    default TextLineCursor openLineCursor(int firstLine, int lineCount, TextReadOperation operation)
        throws IOException {
        return TextLineCursors.open(this, firstLine, lineCount, operation);
    }

    /**
     * Worker-only bounded chunks, at most maximumUtf16Units plus one low surrogate.
     * Optimized providers stream without retaining the complete line; the default may read it
     * completely before exposing chunks. This does not populate an interactive viewport cache.
     */
    default TextChunkCursor openLineChunks(int line, int maximumUtf16Units, TextReadOperation operation)
        throws IOException {
        return TextChunkCursors.open(this, line, maximumUtf16Units, operation);
    }

    /** Sum of logical-line UTF-16 code units, excluding separators; -1 when not known cheaply. */
    default long utf16Length() { return -1L; }

    /** Conservative retained heap weight; -1 when the provider cannot estimate it cheaply. */
    default long retainedBytes() { return -1L; }

    /** Heap needed to retain content/structure, excluding reconstructible provider caches. */
    default long retainedContentBytes() { return retainedBytes(); }

    /**
     * Discards only reconstructible caches while preserving this exact immutable content.
     * Implementations must be thread safe, return promptly without I/O, and keep subsequent
     * explicit worker reads usable. The next cache-only read may request preparation again.
     */
    default void releaseRebuildableCaches() {}

    /** Opaque identity of this exact immutable root, shared by equivalent captures of that root. */
    default Object contentIdentity() { return this; }

    /** Immutable unchanged source ranges; persistent roots override this with their actual pieces. */
    default List<Span> spans() {
        return lineCount() == 0 ? List.of() : List.of(new Span(this, 0, lineCount()));
    }

    record Span(ImmutableLineSource source, int firstLine, int lineCount) {
        public Span {
            Objects.requireNonNull(source, "source");
            if (lineCount <= 0) throw new IllegalArgumentException("A source span must contain lines");
            Objects.checkFromIndexSize(firstLine, lineCount, source.lineCount());
        }
    }
}
