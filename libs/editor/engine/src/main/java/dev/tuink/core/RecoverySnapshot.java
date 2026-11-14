package dev.tuink.core;

import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.ResourceVersion;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.recovery.RecoveryDocument;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import java.time.Instant;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * Full document/state checkpoint for autosave/restore.
 */
public record RecoverySnapshot(
    List<String> lines,
    Position cursor,
    ViewportState viewport,
    Position selectionAnchor,
    boolean dirty,
    DocumentResource currentResource,
    SaveDisposition saveDisposition,
    DocumentFileMetadata fileMetadata,
    ResourceVersion fileBaseline,
    Instant createdAt
) implements RecoveryDocument {
    public RecoverySnapshot {
        ImmutableLineSource source = ImmutableLineSources.sourceOfStrings(lines);
        lines = source == null ? LogicalDocumentLines.copyOfOrEmptyDocument(lines) : ImmutableLineSources.strings(source);
        cursor = cursor == null ? new Position(0, 0) : cursor;
        viewport = viewport == null ? new ViewportState(0, 0, 0, 0) : viewport;
        fileMetadata = fileMetadata == null
            ? DocumentFileMetadata.newDocument(lines.size())
            : fileMetadata;
        if (!fileMetadata.isCompatibleWithLineCount(lines.size())) {
            throw new IllegalArgumentException("File metadata does not match recovery document lines");
        }
        requirePositionInDocument(cursor, lines, "cursor");
        if (selectionAnchor != null) {
            requirePositionInDocument(selectionAnchor, lines, "selection anchor");
        }
        if (viewport.topLine() >= lines.size()) {
            throw new IllegalArgumentException("Viewport top line is outside recovery document");
        }
        saveDisposition = saveDisposition == null
            ? (currentResource == null ? SaveDisposition.CREATE_NEW : SaveDisposition.REPLACE_EXISTING)
            : saveDisposition;
        if (currentResource == null && saveDisposition != SaveDisposition.CREATE_NEW) {
            throw new IllegalArgumentException(
                "A recovery snapshot without a current path cannot replace an existing file"
            );
        }
        if (fileBaseline != null
            && (currentResource == null || saveDisposition != SaveDisposition.REPLACE_EXISTING)) {
            throw new IllegalArgumentException("A file baseline requires an existing current file");
        }
        createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    public static RecoverySnapshot capture(TextModel model, EditorState state) {
        return prepare(model, state).materialize();
    }

    /** Worker validation retains the two position lines, even when a cache can hold only one page. */
    public static RecoverySnapshot fromSourceForRead(ImmutableLineSource source, Position cursor,
        ViewportState viewport, Position anchor, boolean dirty, DocumentResource resource,
        SaveDisposition disposition, DocumentFileMetadata metadata, ResourceVersion baseline,
        Instant createdAt, StorageOperation operation) throws IOException {
        Position caret = cursor == null ? new Position(0, 0) : cursor;
        operation.checkCancelled();
        if (ImmutableLineSources.isInMemory(source)) {
            return new RecoverySnapshot(ImmutableLineSources.strings(source), caret, viewport, anchor,
                dirty, resource, disposition, metadata, baseline, createdAt);
        }
        ImmutableText caretText = ImmutableLineSources.readLine(source, caret.line(), operation);
        ImmutableText anchorText = anchor == null ? null : anchor.line() == caret.line() ? caretText
            : ImmutableLineSources.readLine(source, anchor.line(), operation);
        ImmutableLineSource positioned = new PositionedSource(source, caret.line(), caretText,
            anchor == null ? -1 : anchor.line(), anchorText);
        operation.checkCancelled();
        return new RecoverySnapshot(ImmutableLineSources.strings(positioned), caret, viewport, anchor,
            dirty, resource, disposition, metadata, baseline, createdAt);
    }

    private record PositionedSource(ImmutableLineSource source, int caretLine, ImmutableText caretText,
                                    int anchorLine, ImmutableText anchorText) implements ImmutableLineSource {
        @Override public int lineCount() { return source.lineCount(); }
        @Override public ImmutableText lineText(int line) {
            java.util.Objects.checkIndex(line, lineCount());
            if (line == caretLine) return caretText;
            if (line == anchorLine) return anchorText;
            return source.lineText(line);
        }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
            java.util.Objects.checkIndex(line, lineCount());
            operation.checkCancelled();
            return line == caretLine ? caretText : line == anchorLine ? anchorText : source.readLine(line, operation);
        }
        @Override public long utf16Length() { return source.utf16Length(); }
        @Override public long retainedBytes() {
            return retained(false);
        }
        @Override public long retainedContentBytes() { return retained(true); }
        @Override public void releaseRebuildableCaches() { source.releaseRebuildableCaches(); }
        private long retained(boolean contentOnly) {
            long retained = contentOnly ? source.retainedContentBytes() : source.retainedBytes();
            if (retained < 0) return -1L;
            long units = caretText.length() + (anchorText == null || anchorText == caretText ? 0L : anchorText.length());
            long positions = 512L + 8L * units;
            return retained > Long.MAX_VALUE - positions ? Long.MAX_VALUE : retained + positions;
        }
        @Override public Object contentIdentity() { return source.contentIdentity(); }
        @Override public List<ImmutableLineSource.Span> spans() { return source.spans(); }
    }

    @Override
    public TextPosition caret() {
        return new TextPosition(cursor.line(), cursor.col());
    }

    @Override
    public TextPosition anchor() {
        return selectionAnchor == null ? null : new TextPosition(selectionAnchor.line(), selectionAnchor.col());
    }

    /** Capture immutable text blocks and view fields without flattening document lines. */
    public static Prepared prepare(TextModel model, EditorState state) {
        // Autosave can run after an edit and before the next frame adjusts the
        // viewport. Keep the checkpoint valid without changing the live view.
        ViewportState viewport = state.viewport();
        int topLine = Math.min(viewport.topLine(), model.lineCount() - 1);
        if (topLine != viewport.topLine()) {
            viewport = new ViewportState(topLine, 0, viewport.leftColumn(), viewport.leftVisualColumn());
        }
        return new Prepared(
            model.snapshotTextLines(),
            state.getCursor(),
            viewport,
            state.getSelectionAnchor(),
            state.isDirty(),
            state.getCurrentResource(),
            state.getSaveDisposition(),
            model.fileMetadata(),
            state.getCurrentResource() != null && state.getSaveDisposition() == SaveDisposition.REPLACE_EXISTING
                ? model.fileBaseline() : null,
            Instant.now()
        );
    }

    /** An owner-thread capture which may be materialized by an I/O worker. */
    public record Prepared(
        List<LineText> lines,
        Position cursor,
        ViewportState viewport,
        Position selectionAnchor,
        boolean dirty,
        DocumentResource currentResource,
        SaveDisposition saveDisposition,
        DocumentFileMetadata fileMetadata,
        ResourceVersion fileBaseline,
        Instant createdAt
    ) {
        public Prepared {
            if (TextModel.sourceOfTextLines(lines) == null) lines = List.copyOf(lines);
        }

        public RecoverySnapshot materialize() {
            try { return materialize(StorageOperation.untracked()); }
            catch (IOException failure) { throw new UncheckedIOException(failure); }
        }

        /** Detached preparation validates the captured positions through explicit worker reads. */
        public RecoverySnapshot materialize(StorageOperation operation) throws IOException {
            ImmutableLineSource source = TextModel.sourceOfTextLines(lines);
            if (source != null) return fromSourceForRead(source, cursor, viewport, selectionAnchor, dirty,
                currentResource, saveDisposition, fileMetadata, fileBaseline, createdAt, operation);
            operation.checkCancelled();
            return new RecoverySnapshot(lines.stream().map(LineText::toString).toList(), cursor, viewport,
                selectionAnchor, dirty, currentResource, saveDisposition, fileMetadata, fileBaseline, createdAt);
        }
    }

    private static void requirePositionInDocument(
        Position position,
        List<String> lines,
        String field
    ) {
        if (position.line() >= lines.size() || position.col() > lines.get(position.line()).length()) {
            throw new IllegalArgumentException(field + " is outside recovery document");
        }
        String line = lines.get(position.line());
        int offset = position.col();
        if (offset > 0
            && offset < line.length()
            && Character.isHighSurrogate(line.charAt(offset - 1))
            && Character.isLowSurrogate(line.charAt(offset))) {
            throw new IllegalArgumentException(field + " splits a UTF-16 surrogate pair");
        }
    }
}
