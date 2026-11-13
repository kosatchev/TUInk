package dev.tuink.editor.document;

import java.util.List;
import java.util.Objects;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Immutable document content at one revision, sharing unchanged text blocks. */
public final class DocumentSnapshot implements DocumentView {
    private final DocumentId documentId;
    private final long revision;
    private final ImmutableLineSource source;
    private final List<ImmutableText> textLines;
    private final List<String> strings;

    /** Copies and validates imported strings. */
    public DocumentSnapshot(DocumentId documentId, long revision, List<String> lines) {
        this(ImmutableLineSources.fromStrings(lines), documentId, revision);
    }

    /**
     * Shares immutable values without reading or materializing complete lines.
     * Unknown CharSequence implementations must first be copied by ImmutableText.of.
     */
    public static DocumentSnapshot fromImmutableLines(DocumentId documentId, long revision,
                                                       List<ImmutableText> lines) {
        return new DocumentSnapshot(ImmutableLineSources.fromImmutableLines(lines), documentId, revision);
    }

    /**
     * Captures an already validated immutable root without visiting its lines. Provider-backed
     * snapshots use that root's opaque identity for equality; ordinary imported lists retain
     * content-value equality. Capturing never reads storage or waits for a page.
     */
    public static DocumentSnapshot fromSource(DocumentId documentId, long revision, ImmutableLineSource source) {
        return new DocumentSnapshot(source, documentId, revision);
    }

    private DocumentSnapshot(ImmutableLineSource source, DocumentId documentId, long revision) {
        this.documentId = Objects.requireNonNull(documentId, "documentId");
        if (revision < 0) throw new IllegalArgumentException("Document revision must be non-negative");
        this.source = Objects.requireNonNull(source, "source");
        if (source.lineCount() < 1) {
            throw new IllegalArgumentException("A document snapshot must contain at least one line");
        }
        this.revision = revision;
        this.textLines = ImmutableLineSources.immutableLines(source);
        this.strings = ImmutableLineSources.strings(source);
    }

    @Override public DocumentId documentId() { return documentId; }
    @Override public long revision() { return revision; }
    @Override public int lineCount() { return textLines.size(); }
    @Override public String line(int index) { return textLines.get(index).toString(); }
    @Override public ImmutableText lineText(int index) { return textLines.get(index); }

    public ImmutableLineSource source() { return source; }

    /**
     * Explicit detached-worker view. Unlike the owner snapshot's nonblocking access, this view may
     * load immutable pages and checks the supplied operation before every read.
     */
    public DocumentView forRead(TextReadOperation operation) {
        Objects.requireNonNull(operation, "operation");
        return new DocumentView() {
            @Override public DocumentId documentId() { return documentId; }
            @Override public long revision() { return revision; }
            @Override public int lineCount() { return source.lineCount(); }
            @Override public String line(int index) { return lineText(index).toString(); }
            @Override public ImmutableText lineText(int index) {
                try {
                    return ImmutableLineSources.readLine(source, index, operation);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        };
    }

    /** Compatibility string view; each accessed line is materialized on demand. */
    public List<String> lines() { return strings; }

    /** Immutable logical lines, sharing the snapshot's persistent text blocks without materialization. */
    public List<ImmutableText> immutableLines() { return textLines; }

    public boolean contains(TextPosition position) {
        return position != null && position.line() < lineCount()
            && position.utf16Offset() <= lineText(position.line()).length();
    }

    public boolean contains(TextRange range) {
        return range != null && contains(range.start()) && contains(range.end());
    }

    /** True when the offset does not split a UTF-16 surrogate pair. */
    public boolean isCodePointBoundary(TextPosition position) {
        if (!contains(position)) return false;
        ImmutableText line = lineText(position.line());
        int offset = position.utf16Offset();
        return offset == 0 || offset == line.length()
            || !Character.isHighSurrogate(line.charAt(offset - 1))
            || !Character.isLowSurrogate(line.charAt(offset));
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof DocumentSnapshot snapshot) || revision != snapshot.revision
            || !documentId.equals(snapshot.documentId)) return false;
        return ImmutableLineSources.equalSources(source, snapshot.source);
    }

    @Override public int hashCode() { return 31 * documentId.hashCode() + Long.hashCode(revision); }
    @Override public String toString() {
        return "DocumentSnapshot[documentId=" + documentId + ", revision=" + revision + ", lineCount=" + lineCount() + "]";
    }
}
