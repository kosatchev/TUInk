package dev.tuink.core;

import dev.tuink.editor.diff.LineageDiff;

import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.AbstractList;
import java.util.List;

/** Detached derived work; no mutable document or view is retained by the worker. */
final class GutterDiffWork implements PreparedTextRead {
    private final Object savedKey, openedKey;
    private final long revision;
    private final ImmutableLineSource saved, opened, current;
    private final LineDiff provider;
    private final LineDiff.Algorithm algorithm;
    private final long maximumWork;
    private final boolean exact;
    private final boolean repository;
    private final Committed previous;
    private volatile Result result;
    private volatile IOException failure;

    GutterDiffWork(Object savedKey, Object openedKey, ImmutableLineSource saved, ImmutableLineSource opened,
                   ImmutableLineSource current, long revision, LineDiff provider, LineDiff.Algorithm algorithm,
                   long maximumWork, boolean exact, boolean repository, Committed previous) {
        this.savedKey = savedKey; this.openedKey = openedKey; this.revision = revision;
        this.saved = saved; this.opened = opened; this.current = current;
        this.provider = provider; this.algorithm = algorithm; this.maximumWork = maximumWork;
        this.exact = exact;
        this.repository = repository;
        this.previous = previous;
    }

    boolean matches(Object saved, Object opened, long revision, LineDiff.Algorithm algorithm) {
        return savedKey == saved && openedKey == opened && this.revision == revision && this.algorithm == algorithm;
    }

    boolean done() { return result != null || failure != null; }
    Result result() { return result; }

    @Override public void read(TextReadOperation operation) throws IOException {
        if (failure != null) throw failure;
        if (result != null) return;
        long started = System.nanoTime();
        try {
            var bufferComparison = compareWithCurrent(saved, operation);
            List<LineEdit> savedEdits = visibleEdits(bufferComparison);
            Committed committed = null;
            List<LineEdit> openedEdits;
            if (repository) {
                if (opened != null) {
                    if (previous != null && previous.matches(savedKey, openedKey, algorithm)) {
                        committed = previous;
                    } else {
                        var comparison = provider.compareSaved(savedText(opened, operation), savedText(saved, operation));
                        committed = new Committed(savedKey, openedKey, algorithm, visibleEdits(comparison));
                    }
                }
                openedEdits = committed == null ? List.of() : committed.edits();
            } else {
                openedEdits = savedKey == openedKey ? savedEdits
                    : visibleEdits(compareWithCurrent(opened, operation));
            }
            operation.checkCancelled();
            result = new Result(savedEdits, openedEdits, bufferComparison.edits(), committed, System.nanoTime() - started);
        } catch (IOException | UncheckedIOException failed) {
            IOException readFailure = failed instanceof UncheckedIOException wrapped ? wrapped.getCause() : (IOException) failed;
            if (!operation.cancelled() && !Thread.currentThread().isInterrupted()
                && !(readFailure instanceof java.io.InterruptedIOException)) failure = readFailure;
            throw readFailure;
        } catch (RuntimeException | OutOfMemoryError failed) {
            failure = new IOException("Cannot prepare document change markers", failed);
            throw failure;
        }
    }

    private LineDiff.Result compareWithCurrent(ImmutableLineSource before, TextReadOperation operation) throws IOException {
        if (before.contentIdentity() == current.contentIdentity()) return new LineDiff.Result(List.of(), false);
        if (exact)
            return provider.compareSaved(lines(before, before.lineCount(), operation), lines(current, current.lineCount(), operation));
        return new LineDiff.Result(LineageDiff.compute(before, current, provider, algorithm, maximumWork, operation), false);
    }

    private static List<LineEdit> visibleEdits(LineDiff.Result comparison) {
        return comparison.limited() ? List.of() : comparison.edits();
    }

    private static List<? extends CharSequence> savedText(ImmutableLineSource source, TextReadOperation operation)
            throws IOException {
        int count = source.lineCount();
        // The editor includes an empty cursor row after a final newline.
        int size = count > 0 && source.readLine(count - 1, operation).length() == 0 ? count - 1 : count;
        return lines(source, size, operation);
    }

    private static List<? extends CharSequence> lines(ImmutableLineSource source, int size, TextReadOperation operation) {
        return new AbstractList<>() {
            @Override public int size() { return size; }
            @Override public CharSequence get(int index) {
                java.util.Objects.checkIndex(index, size);
                try { return source.readLine(index, operation); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
            }
        };
    }

    record Committed(Object savedKey, Object headKey, LineDiff.Algorithm algorithm, List<LineEdit> edits) {
        boolean matches(Object saved, Object head, LineDiff.Algorithm mode) {
            return savedKey == saved && headKey == head && algorithm == mode;
        }
    }

    record Result(List<LineEdit> saved, List<LineEdit> opened, List<LineEdit> bufferEdits,
                  Committed committed, long durationNanos) {}
}
