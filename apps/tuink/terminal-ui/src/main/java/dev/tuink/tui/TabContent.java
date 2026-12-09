package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.log.LogFrame;
import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Immutable read scope. A log has its own revision and coordinates even when its
 * editor is empty. No view, mutable session or save authority travels to a worker.
 */
record TabContent(DocumentSnapshot snapshot, AvailableText ranges, Window window) {
    /** A fully decoded byte window can still omit most of the file. */
    enum Window { NONE, CURRENT, PREVIOUS }

    /** A failed live read contributes neither its last frame nor its dormant editor. */
    static final TabContent UNAVAILABLE = new TabContent(null, AvailableText.capture(null, null, null), Window.NONE);

    static TabContent capture(TerminalEditorApp.EditorTab tab) {
        var log = captureLog(tab);
        return log != null ? log : new TabContent(tab.documentSession().document().snapshot(), null, Window.NONE);
    }

    static TabContent captureLog(TerminalEditorApp.EditorTab tab) {
        var log = tab.uiState().log;
        return log == null ? null : log.searchContent();
    }

    static TabContent capture(DocumentId id, long revision, AvailableText text) {
        return capture(id, revision, text, Window.NONE);
    }

    static TabContent capture(DocumentId id, long revision, AvailableText text, Window window) {
        // An unopened reader has no rows. Inventing an empty line would match ^$.
        if (text.count() == 0) return new TabContent(null, text, window);
        ImmutableLineSource lines;
        if (text.tailCount() == 0) lines = text.prefix;
        else if (text.headCount() == 0)
            lines = ImmutableLineSources.slice(text.tail, text.tailSkip, text.tail.lineCount());
        else lines = new JoinedRanges(text);
        return new TabContent(DocumentSnapshot.fromSource(id, revision, lines), text, window);
    }

    boolean complete() { return window == Window.NONE && (ranges == null || ranges.complete); }

    /** A local query may decorate another tab only from a complete, already resident copy. */
    ImmutableLineSource residentLogText() {
        if (window != Window.NONE || ranges == null || snapshot == null) return null;
        if (ranges.complete && ImmutableLineSources.isInMemory(snapshot.source())) return snapshot.source();
        // Even a small prepared log can be disk-backed. Its live frame may cover the same bytes.
        if (ranges.tailIdentity instanceof LogFrame frame && frame.coversAllText()
            && frame.endByteOffset() >= ranges.readyBytes) return ranges.tail;
        return null;
    }

    PartialSearchController.Hit hit(int line, int start, int end) {
        Objects.checkIndex(line, snapshot.lineCount());
        if (line < ranges.headCount()) return new PartialSearchController.Hit(false, line, start, end);
        return new PartialSearchController.Hit(true, line - ranges.headCount() + ranges.tailSkip, start, end);
    }

    /** Dense row numbers omit the visual gap. Spans preserve sequential provider reads. */
    private record JoinedRanges(AvailableText text) implements ImmutableLineSource {
        @Override public int lineCount() { return text.headCount() + text.tailCount(); }

        @Override public ImmutableText lineText(int line) {
            return line < text.headCount() ? text.prefix.lineText(line)
                : text.tail.lineText(line - text.headCount() + text.tailSkip);
        }

        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            return line < text.headCount() ? text.prefix.readLine(line, operation)
                : text.tail.readLine(line - text.headCount() + text.tailSkip, operation);
        }

        @Override public List<Span> spans() {
            return List.of(new Span(text.prefix, 0, text.headCount()),
                new Span(text.tail, text.tailSkip, text.tailCount()));
        }
    }
}
