package dev.tuink.editor.diff;

import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Skips shared source ranges before invoking a bounded diff on changed gaps. */
public final class LineageDiff {
    private final ImmutableLineSource before;
    private final ImmutableLineSource after;
    private final LineDiff provider;
    private final LineDiff.Algorithm algorithm;
    private final TextReadOperation operation;
    private final List<LineEdit> edits = new ArrayList<>();
    private long remaining;

    private LineageDiff(ImmutableLineSource before, ImmutableLineSource after, LineDiff provider,
                        LineDiff.Algorithm algorithm, long maximumWork, TextReadOperation operation) {
        this.before = before; this.after = after; this.provider = provider;
        this.algorithm = algorithm; this.remaining = maximumWork; this.operation = operation;
    }

    public static List<LineEdit> compute(ImmutableLineSource before, ImmutableLineSource after, LineDiff provider,
                                   LineDiff.Algorithm algorithm, long maximumWork, TextReadOperation operation)
        throws IOException {
        operation.checkCancelled();
        if (before.contentIdentity() == after.contentIdentity()) return List.of();
        try {
            return new LineageDiff(before, after, provider, algorithm, maximumWork, operation).compute();
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    private List<LineEdit> compute() throws IOException {
        var oldPieces = pieces(before);
        var newPieces = pieces(after);
        if ((long) oldPieces.size() + newPieces.size() > remaining) {
            return List.of(new LineEdit(0, before.lineCount(), 0, after.lineCount()));
        }
        IdentityHashMap<Object, List<Piece>> sources = new IdentityHashMap<>();
        for (Piece piece : oldPieces) sources.computeIfAbsent(piece.source.contentIdentity(), ignored -> new ArrayList<>()).add(piece);
        int oldCursor = 0, newCursor = 0;
        for (Piece piece : newPieces) {
            operation.checkCancelled();
            List<Piece> candidates = sources.get(piece.source.contentIdentity());
            if (candidates == null) continue;
            int offset = 0;
            while (offset < piece.count) {
                Anchor best = null;
                for (Piece old : candidates) {
                    if (--remaining <= 0) break;
                    int first = Math.max(piece.first + offset, old.first + Math.max(0, oldCursor - old.documentLine));
                    int end = Math.min(piece.first + piece.count, old.first + old.count);
                    int previous = old.documentLine + first - old.first;
                    int current = piece.documentLine + first - piece.first;
                    if (first >= end || previous < oldCursor || current < newCursor) continue;
                    Anchor candidate = new Anchor(previous, current, end - first, first - piece.first);
                    if (best == null || current < best.current || current == best.current && previous < best.previous) best = candidate;
                }
                if (best == null) break;
                gap(oldCursor, best.previous, newCursor, best.current);
                oldCursor = best.previous + best.count;
                newCursor = best.current + best.count;
                offset = best.offset + best.count;
            }
        }
        gap(oldCursor, before.lineCount(), newCursor, after.lineCount());
        return List.copyOf(edits);
    }

    private void gap(int oldFirst, int oldEnd, int newFirst, int newEnd) throws IOException {
        operation.checkCancelled();
        if (oldFirst == oldEnd && newFirst == newEnd) return;
        long lines = (long) oldEnd - oldFirst + newEnd - newFirst;
        if (oldFirst == oldEnd || newFirst == newEnd || lines > remaining) {
            edits.add(new LineEdit(oldFirst, oldEnd, newFirst, newEnd));
            return;
        }
        remaining -= lines;
        List<LineEdit> compared = provider.compute(range(before, oldFirst, oldEnd), range(after, newFirst, newEnd),
            algorithm, Math.max(1, remaining));
        for (LineEdit edit : compared) edits.add(new LineEdit(oldFirst + edit.beforeStart(), oldFirst + edit.beforeEnd(),
            newFirst + edit.afterStart(), newFirst + edit.afterEnd()));
    }

    private List<? extends CharSequence> range(ImmutableLineSource source, int from, int to) {
        return new AbstractList<CharSequence>() {
            @Override public int size() { return to - from; }
            @Override public CharSequence get(int index) {
                java.util.Objects.checkIndex(index, size());
                try { return source.readLine(from + index, operation); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
            }
        };
    }

    private static List<Piece> pieces(ImmutableLineSource source) {
        List<Piece> result = new ArrayList<>();
        int at = 0;
        for (var span : source.spans()) {
            result.add(new Piece(span.source(), span.firstLine(), span.lineCount(), at));
            at += span.lineCount();
        }
        if (at != source.lineCount()) throw new IllegalArgumentException("Source spans do not describe the document");
        return result;
    }

    private record Piece(ImmutableLineSource source, int first, int count, int documentLine) {}
    private record Anchor(int previous, int current, int count, int offset) {}
}
