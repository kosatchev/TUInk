package dev.tuink.workbench.jvm.recovery;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.CanonicalTextSource;
import dev.tuink.editor.storage.ImmutableLineSeparatorSource;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoverySegmentsTest {
    @TempDir Path temporary;

    @Test
    void reusesImmutableBasesAcrossEditsAndPreservesLiteralBomAndTrailingEmptyLine() throws Exception {
        RecoverySegments store = new RecoverySegments(temporary.resolve("draft.blobs"));
        CountingSource base = new CountingSource("\uFEFFfirst", "middle", "last", "");
        var first = store.capture(base, LineSeparatorSequence.repeated("\n", 3), StorageOperation.untracked());
        CountingSource replacement = new CountingSource("edited");
        ImmutableLineSource edited = composite(List.of(new ImmutableLineSource.Span(base, 0, 1),
            new ImmutableLineSource.Span(replacement, 0, 1), new ImmutableLineSource.Span(base, 2, 2)));
        var second = store.capture(edited, LineSeparatorSequence.copyOf(List.of("\r\n", "\r", "\n")),
            StorageOperation.untracked());
        var third = store.capture(edited, LineSeparatorSequence.copyOf(List.of("\r\n", "\r", "\n")),
            StorageOperation.untracked());

        assertEquals(1, base.exports.get(), "unchanged base must not be recopied every autosave");
        assertEquals(1, replacement.exports.get());
        assertEquals(second.text(), third.text());
        assertEquals(2, blobCount(temporary.resolve("draft.blobs"), ".text"));
        var old = store.restore(first.text(), first.separators(), StorageOperation.untracked());
        var restored = store.restore(second.text(), second.separators(), StorageOperation.untracked());
        assertEquals(List.of("\uFEFFfirst", "middle", "last", ""), workerLines(old.text()));
        assertEquals(List.of("\uFEFFfirst", "edited", "last", ""), workerLines(restored.text()));
        assertEquals(List.of("\r\n", "\r", "\n"), restored.separators());

        store.prune(second.blobs());
        store.capture(restored.text(), restored.separators(), StorageOperation.untracked());
        assertEquals(2, blobCount(temporary.resolve("draft.blobs"), ".text"),
            "restored ranges must retain their existing durable blob identities");
    }

    @Test
    void packsMixedEndingsOnceAndRestoredPagesSurviveDeletingDurableDraft() throws Exception {
        int count = 4 * 64 * 1024 + 7;
        AtomicInteger reads = new AtomicInteger();
        ImmutableLineSeparatorSource endings = new ImmutableLineSeparatorSource() {
            @Override public int size() { return count; }
            @Override public String get(int index) { throw new AssertionError("capture must use worker reads"); }
            @Override public String read(int index, StorageOperation operation) throws IOException {
                operation.checkCancelled(); reads.incrementAndGet(); return ending(index);
            }
        };
        ImmutableLineSource text = new CanonicalTextSource() {
            @Override public int lineCount() { return count + 1; }
            @Override public ImmutableText lineText(int line) { return ImmutableText.of(""); }
            @Override public boolean writeCanonical(OutputStream output, int first, int lines,
                boolean trailing, StorageOperation operation) throws IOException {
                byte[] bytes = new byte[8192]; java.util.Arrays.fill(bytes, (byte) '\n');
                int remaining = lines - 1 + (trailing ? 1 : 0);
                while (remaining > 0) {
                    operation.checkCancelled(); int size = Math.min(bytes.length, remaining);
                    output.write(bytes, 0, size); remaining -= size;
                }
                return true;
            }
        };
        RecoverySegments store = new RecoverySegments(temporary.resolve("mixed.blobs"));
        var captured = store.capture(text, LineSeparatorSequence.fromSource(endings), StorageOperation.untracked());
        store.capture(text, LineSeparatorSequence.fromSource(endings), StorageOperation.untracked());
        assertEquals(count, reads.get());
        var restored = store.restore(captured.text(), captured.separators(), StorageOperation.untracked());
        assertThrows(TextReadPendingException.class, () -> restored.separators().get(count - 1));
        // Neither the packed separators nor text pages depend on the durable recovery names after restore.
        store.delete();
        assertEquals(ending(count - 1), restored.separators().read(count - 1, StorageOperation.untracked()));
        assertEquals(ending(0), restored.separators().read(0, StorageOperation.untracked()));
        assertEquals("", restored.text().readLine(count, StorageOperation.untracked()).toString());
    }

    @Test
    void rejectsChangedBlobsAndMalformedRangesWithoutChangingPriorManifest() throws Exception {
        RecoverySegments store = new RecoverySegments(temporary.resolve("draft.blobs"));
        var saved = store.capture(new CountingSource("alpha", "beta"), List.of("\n"), StorageOperation.untracked());
        assertThrows(IOException.class, () -> store.validate(saved.text().replace(":0:2\n", ":2:2\n"), saved.separators()));
        assertThrows(IOException.class, () -> store.validate(saved.text().replaceFirst("[0-9a-f]{32}", "../escape"), saved.separators()));
        assertThrows(IOException.class, () -> store.validate(saved.text(), "segments1:2147483647;"));
        assertEquals(List.of("alpha", "beta"), workerLines(store.restore(saved.text(), saved.separators(),
            StorageOperation.untracked()).text()));
        Path blob;
        try (var files = Files.list(temporary.resolve("draft.blobs"))) {
            blob = files.filter(path -> path.toString().endsWith(".text")).findFirst().orElseThrow();
        }
        try { Files.setPosixFilePermissions(blob, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")); }
        catch (UnsupportedOperationException ignored) { }
        Files.writeString(blob, "omega\nbeta", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> store.restore(saved.text(), saved.separators(), StorageOperation.untracked()));
    }

    static List<String> workerLines(ImmutableLineSource source) throws IOException {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        for (int line = 0; line < source.lineCount(); line++) lines.add(source.readLine(line, StorageOperation.untracked()).toString());
        return lines;
    }

    static long blobCount(Path directory, String suffix) throws IOException {
        try (var files = Files.list(directory)) { return files.filter(path -> path.toString().endsWith(suffix)).count(); }
    }

    static String ending(int index) { return switch (index % 3) { case 0 -> "\n"; case 1 -> "\r\n"; default -> "\r"; }; }

    static ImmutableLineSource composite(List<ImmutableLineSource.Span> spans) {
        return new ImmutableLineSource() {
            @Override public int lineCount() { return spans.stream().mapToInt(Span::lineCount).sum(); }
            @Override public List<Span> spans() { return spans; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("worker-only test source"); }
            @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
                for (Span span : spans) {
                    if (line < span.lineCount()) return span.source().readLine(span.firstLine() + line, operation);
                    line -= span.lineCount();
                }
                throw new IndexOutOfBoundsException();
            }
        };
    }

    static class CountingSource implements CanonicalTextSource {
        final List<String> lines;
        final AtomicInteger exports = new AtomicInteger();
        CountingSource(String... lines) { this.lines = List.of(lines); }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) { throw new AssertionError("owner must not fault text"); }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
            operation.checkCancelled(); return ImmutableText.of(lines.get(line));
        }
        @Override public boolean writeCanonical(OutputStream output, int first, int count, boolean trailing,
            StorageOperation operation) throws IOException {
            exports.incrementAndGet(); operation.checkCancelled();
            output.write((String.join("\n", lines.subList(first, first + count)) + (trailing ? "\n" : ""))
                .getBytes(StandardCharsets.UTF_8));
            return true;
        }
    }
}
