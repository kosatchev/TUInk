package dev.tuink.core;

import dev.tuink.editor.diff.LineageDiff;

import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.util.List;

/** Detached derived work; no mutable document or view is retained by the worker. */
final class GutterDiffWork implements PreparedTextRead {
    private final Object savedKey, openedKey, currentKey;
    private final ImmutableLineSource saved, opened, current;
    private final LineDiff provider;
    private final LineDiff.Algorithm algorithm;
    private final long maximumWork;
    private volatile Result result;
    private volatile IOException failure;

    GutterDiffWork(Object savedKey, Object openedKey, ImmutableLineSource saved, ImmutableLineSource opened,
                   ImmutableLineSource current, LineDiff provider, LineDiff.Algorithm algorithm, long maximumWork) {
        this.savedKey = savedKey; this.openedKey = openedKey; this.currentKey = current.contentIdentity();
        this.saved = saved; this.opened = opened; this.current = current;
        this.provider = provider; this.algorithm = algorithm; this.maximumWork = maximumWork;
    }

    boolean matches(Object saved, Object opened, ImmutableLineSource current, LineDiff.Algorithm algorithm) {
        return savedKey == saved && openedKey == opened && currentKey == current.contentIdentity() && this.algorithm == algorithm;
    }

    boolean done() { return result != null || failure != null; }
    Result result() { return result; }

    @Override public void read(TextReadOperation operation) throws IOException {
        if (failure != null) throw failure;
        if (result != null) return;
        long started = System.nanoTime();
        try {
            List<LineEdit> savedEdits = LineageDiff.compute(saved, current, provider, algorithm, maximumWork, operation);
            List<LineEdit> openedEdits = savedKey == openedKey ? savedEdits
                : LineageDiff.compute(opened, current, provider, algorithm, maximumWork, operation);
            operation.checkCancelled();
            result = new Result(savedEdits, openedEdits, System.nanoTime() - started);
        } catch (IOException failed) {
            if (!operation.cancelled() && !Thread.currentThread().isInterrupted()
                && !(failed instanceof java.io.InterruptedIOException)) failure = failed;
            throw failed;
        } catch (RuntimeException | OutOfMemoryError failed) {
            failure = new IOException("Cannot prepare document change markers", failed);
            throw failure;
        }
    }

    record Result(List<LineEdit> saved, List<LineEdit> opened, long durationNanos) {}
}
