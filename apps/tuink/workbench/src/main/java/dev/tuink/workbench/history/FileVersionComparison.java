package dev.tuink.workbench.history;

import dev.tuink.editor.diff.TextComparison;
import dev.tuink.editor.diff.LineageDiff;
import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Worker-only comparison: shared immutable ranges are skipped before reading changed gaps. */
public final class FileVersionComparison {
    @FunctionalInterface public interface Renderer {
        TextComparison render(String beforeLabel, String afterLabel, List<String> before,
            List<String> after, List<LineEdit> edits, BooleanSupplier cancelled) throws InterruptedException;
    }
    private final LineDiff diff;
    private final Renderer renderer;
    public FileVersionComparison(LineDiff diff, Renderer renderer) {
        this.diff = java.util.Objects.requireNonNull(diff);
        this.renderer = java.util.Objects.requireNonNull(renderer);
    }
    public static final int MAX_TEXT = 1024 * 1024, MAX_LINES = 12000, MAX_LINE = 65536;
    public record Version(ImmutableLineSource text, DocumentFileMetadata metadata, String label) {}
    public TextComparison compare(FileVersion before, FileVersion after, BooleanSupplier cancelled) throws IOException {
        var left = before.content().read(cancelled); var right = after.content().read(cancelled);
        var result = compare(new Version(left.text(), left.metadata(), before.label()), new Version(right.text(), right.metadata(), after.label()), cancelled);
        before.content().validate(cancelled); after.content().validate(cancelled);
        return result;
    }
    public TextComparison compare(Version before, Version after, BooleanSupplier cancelled) {
        before = bounded(before); after = bounded(after);
        var operation = new TextReadOperation() {
            public boolean cancelled() { return cancelled.getAsBoolean() || Thread.currentThread().isInterrupted(); }
            public void checkCancelled() throws InterruptedIOException {
                if (cancelled()) throw new InterruptedIOException("Local comparison cancelled");
            }
        };
        try {
            List<String> left = physical(before, operation), right = physical(after, operation);
            var leftSource = ImmutableLineSources.slice(before.text(), 0, left.size());
            var rightSource = ImmutableLineSources.slice(after.text(), 0, right.size());
            var edits = new ArrayList<>(LineageDiff.compute(leftSource, rightSource, diff,
                LineDiff.Algorithm.HISTOGRAM, 8_000_000L, operation));
            boolean leftNewline = before.text().lineCount() > left.size();
            boolean rightNewline = after.text().lineCount() > right.size();
            if (leftNewline != rightNewline) {
                var end = new LineEdit(Math.max(0, left.size() - 1), left.size(), Math.max(0, right.size() - 1), right.size());
                if (!edits.isEmpty()) {
                    var previous = edits.get(edits.size() - 1);
                    if (previous.beforeEnd() >= end.beforeStart() || previous.afterEnd() >= end.afterStart()) {
                        edits.remove(edits.size() - 1);
                        end = new LineEdit(Math.min(previous.beforeStart(), end.beforeStart()), end.beforeEnd(),
                            Math.min(previous.afterStart(), end.afterStart()), end.afterEnd());
                    }
                }
                edits.add(end);
            }
            var text = renderer.render(before.label(), after.label(), left, right, edits, cancelled);
            if (formatChanged(before.metadata(), after.metadata(), operation)) {
                var rows = new ArrayList<>(text.rows());
                rows.add(new TextComparison.Row('h', -1, -1, -1,
                    "File format changed: encoding/BOM/line endings - " + before.metadata().charset().name()
                    + " -> " + after.metadata().charset().name()));
                return new TextComparison(rows, text.hunks(), text.detailLimited(), "File format changed");
            }
            return text;
        } catch (IOException inaccessible) { throw new UncheckedIOException(inaccessible); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalArgumentException("Comparison cancelled"); }
    }
    private static Version bounded(Version value) {
        var source = value.text();
        if (source.lineCount() > MAX_LINES + 1 || source.utf16Length() > MAX_TEXT) throw limit();
        var read = new java.util.BitSet(source.lineCount());
        return new Version(new ImmutableLineSource() {
            private long units;
            public int lineCount() { return source.lineCount(); }
            public long utf16Length() { return source.utf16Length(); }
            public Object contentIdentity() { return source.contentIdentity(); }
            public List<Span> spans() { return source.spans(); }
            private ImmutableText account(int index, ImmutableText text) {
                if (text.length() > MAX_LINE) throw limit();
                if (!read.get(index)) {
                    units += text.length() + 2L; read.set(index);
                    if (units > MAX_TEXT) throw limit();
                }
                return text;
            }
            public ImmutableText lineText(int index) { return account(index, source.lineText(index)); }
            public ImmutableText readLine(int index, TextReadOperation operation) throws IOException {
                return account(index, ImmutableLineSources.readLine(source, index, operation));
            }
        }, value.metadata(), value.label());
    }
    private static boolean formatChanged(DocumentFileMetadata before, DocumentFileMetadata after,
        TextReadOperation operation) throws IOException {
        if (!before.charset().equals(after.charset()) || before.bomKind() != after.bomKind()
            || !before.defaultLineSeparator().equals(after.defaultLineSeparator())) return true;
        var left = before.lineSeparators(); var right = after.lineSeparators();
        if (left == right || left.size() != right.size()) return false;
        var read = StorageOperation.untracked();
        for (int i = 0; i < left.size(); i++) {
            operation.checkCancelled();
            if (!LineSeparatorSequence.read(left, i, read).equals(LineSeparatorSequence.read(right, i, read))) return true;
        }
        return false;
    }
    private static IllegalArgumentException limit() {
        return new IllegalArgumentException("File Diff limit: 1 MiB of text, 12000 lines, 65536 characters per line");
    }
    private static List<String> physical(Version value, TextReadOperation operation) throws IOException {
        var source = value.text(); int count = source.lineCount();
        if (count > MAX_LINES + 1 || source.utf16Length() > MAX_TEXT)
            throw limit();
        if (ImmutableLineSources.readLine(source, count - 1, operation).length() == 0) count--;
        if (count > MAX_LINES) throw limit();
        final int size = count;
        return new AbstractList<>() {
            public int size() { return size; }
            public String get(int index) {
                java.util.Objects.checkIndex(index, size);
                try {
                    var line = ImmutableLineSources.readLine(source, index, operation);
                    return line.toString() + (index < value.metadata().lineSeparators().size() ? "\n" : "");
                } catch (IOException failure) { throw new UncheckedIOException(failure); }
            }
        };
    }
}
