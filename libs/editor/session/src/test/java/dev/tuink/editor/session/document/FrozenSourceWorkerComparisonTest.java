package dev.tuink.editor.session.document;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.*;
import dev.tuink.verification.MemoryDocumentStorage;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;

class FrozenSourceWorkerComparisonTest {
    @Test
    void providerTextAndEolAreComparedOnTheWorkerAndReplayNeverReadsThem() throws Exception {
        Fixture fixture = fixture();
        FrozenDocumentSession frozen = fixture.frozen;
        DocumentSnapshot original = frozen.source().text();
        var incoming = new WorkerOnlyLines(List.of("same", "new", ""));
        var loaded = load(fixture.storage, incoming, "new");
        var preparation = frozen.prepareExternal();
        assertEquals(0, incoming.reads);

        var comparison = worker(() -> preparation.compare(loaded, StorageOperation.untracked()));

        assertTrue(comparison.changed());
        assertTrue(incoming.reads > 0);
        assertSame(original, frozen.source().text());
        int calls = fixture.storage.calls();
        assertTrue(frozen.acceptExternal(preparation, comparison, true));
        assertEquals(calls, fixture.storage.calls());
        assertSame(incoming, frozen.source().text().source());
        assertFalse(frozen.unsavedExternalChanges());
        assertTrue(frozen.undoExternal());
        assertSame(original.source(), frozen.source().text().source());
        assertTrue(frozen.unsavedExternalChanges());
        assertTrue(frozen.redoExternal());
        assertSame(incoming, frozen.source().text().source());
        assertFalse(frozen.unsavedExternalChanges());
        assertFalse(frozen.acceptExternal(preparation, comparison, true));
    }

    @Test
    void anEqualProviderVersionReusesTheCurrentRootAndCancellationOrStaleProofCannotPublish() throws Exception {
        Fixture fixture = fixture();
        FrozenDocumentSession frozen = fixture.frozen;
        DocumentSnapshot original = frozen.source().text();
        var incoming = new WorkerOnlyLines(List.of("same", "old", ""));
        var loaded = load(fixture.storage, incoming, "same bytes");
        var preparation = frozen.prepareExternal();
        StorageOperation cancelled = StorageOperation.untracked();
        cancelled.requestCancellation();
        assertThrows(InterruptedIOException.class, () -> worker(() -> preparation.compare(loaded, cancelled)));
        assertEquals(0, incoming.reads);
        var comparison = worker(() -> preparation.compare(loaded, StorageOperation.untracked()));
        assertFalse(comparison.changed());
        assertTrue(frozen.acceptExternal(preparation, comparison, true));
        assertSame(original, frozen.source().text());
        assertFalse(frozen.canUndoExternal());

        var next = frozen.prepareExternal();
        var changed = load(fixture.storage, new WorkerOnlyLines(List.of("changed", "old", "")), "changed");
        var proof = worker(() -> next.compare(changed, StorageOperation.untracked()));
        var other = FrozenDocumentSession.create(frozen.source());
        assertThrows(IllegalArgumentException.class, () -> other.acceptExternal(next, proof, true));
        ResourceBinding expected = frozen.binding();
        assertTrue(frozen.relocateResource(expected,
            new ResourceBinding(fixture.storage.resource("moved.md"), expected.disposition(), expected.version())));
        assertFalse(frozen.acceptExternal(next, proof, true));
        assertSame(original, frozen.source().text());
    }

    @Test
    void recoverableCachesDoNotConsumeHistoryButActualImportReservationStillApplies() throws Exception {
        var storage = new MemoryDocumentStorage();
        var current = new WorkerOnlyLines(List.of("same", "old", ""), 96L * 1024 * 1024, 1024);
        var originalLoad = load(storage, current, "original");
        var original = DocumentSnapshot.fromSource(new DocumentId("cache-history"), 1, current);
        var frozen = FrozenDocumentSession.create(new FrozenDocumentSource(original, originalLoad.metadata(),
            new ResourceBinding(originalLoad.resource(), originalLoad.disposition(), originalLoad.baseline())));
        var incoming = new WorkerOnlyLines(List.of("same", "new", ""));
        var loaded = load(storage, incoming, "changed");
        var prepared = frozen.prepareExternal();
        var comparison = worker(() -> prepared.compare(loaded, StorageOperation.untracked()));
        int reads = current.reads + incoming.reads;
        assertTrue(frozen.acceptExternal(prepared, comparison, true));
        assertEquals(1, current.releases);
        assertEquals(current.content, current.retainedBytes());
        assertEquals(0, incoming.releases, "The current source must keep its interactive cache");
        assertEquals(reads, current.reads + incoming.reads, "History retirement must perform no text I/O");
        assertTrue(frozen.undoExternal());
        assertSame(current, frozen.source().text().source());
        assertEquals(1, incoming.releases, "Undo must retire the source that enters redo history");
        assertTrue(frozen.redoExternal());
        assertEquals(2, current.releases, "Redo must retire the source that enters undo history");
        assertEquals(reads, current.reads + incoming.reads);

        var excessive = load(storage,
            new WorkerOnlyLines(List.of("same", "too-large", ""), Long.MAX_VALUE - 1024 * 1024L, 1024), "large");
        var next = frozen.prepareExternal();
        assertThrows(dev.tuink.core.DocumentEditLimitException.class,
            () -> worker(() -> next.compare(excessive, StorageOperation.untracked())));
    }

    @Test
    void formatOnlyHistoryKeepsTheSharedCurrentTextCache() throws Exception {
        var storage = new MemoryDocumentStorage();
        var current = new WorkerOnlyLines(List.of("same", "old", ""), 96L * 1024 * 1024, 1024);
        var originalLoad = load(storage, current, "original");
        var original = DocumentSnapshot.fromSource(new DocumentId("format-cache-history"), 1, current);
        var frozen = FrozenDocumentSession.create(new FrozenDocumentSource(original, originalLoad.metadata(),
            new ResourceBinding(originalLoad.resource(), originalLoad.disposition(), originalLoad.baseline())));
        var sameLines = new WorkerOnlyLines(List.of("same", "old", ""));
        var incoming = load(storage, sameLines, "format-change");
        var loaded = DocumentLoad.fromSource(incoming.resource(), sameLines,
            DocumentFileMetadata.canonical(StandardCharsets.UTF_8, BomKind.UTF_8, "\n", 3),
            incoming.baseline(), incoming.disposition());
        var prepared = frozen.prepareExternal();
        var comparison = worker(() -> prepared.compare(loaded, StorageOperation.untracked()));
        assertTrue(comparison.changed());
        assertTrue(frozen.acceptExternal(prepared, comparison, true));
        assertSame(current, frozen.source().text().source());
        assertTrue(frozen.undoExternal());
        assertTrue(frozen.redoExternal());
        assertEquals(0, current.releases, "Format-only history shares the current text root");
    }

    private static Fixture fixture() throws Exception {
        var storage = new MemoryDocumentStorage();
        var lines = new WorkerOnlyLines(List.of("same", "old", ""));
        DocumentLoad loaded = load(storage, lines, "original");
        var snapshot = DocumentSnapshot.fromSource(new DocumentId("frozen"), 7, lines);
        var source = new FrozenDocumentSource(snapshot, loaded.metadata(),
            new ResourceBinding(loaded.resource(), loaded.disposition(), loaded.baseline()));
        return new Fixture(storage, FrozenDocumentSession.create(source));
    }

    private static DocumentLoad load(MemoryDocumentStorage storage, WorkerOnlyLines lines, String content) throws Exception {
        storage.put("document.md", content.getBytes(StandardCharsets.UTF_8));
        DocumentLoad binding = storage.load(storage.resource("document.md"), DocumentOpenMode.DETECT, false);
        Thread owner = Thread.currentThread();
        var separators = LineSeparatorSequence.fromSource(new ImmutableLineSeparatorSource() {
            @Override public int size() { return 2; }
            @Override public String get(int index) { throw new AssertionError("Owner read provider EOL"); }
            @Override public String read(int index, StorageOperation operation) throws IOException {
                operation.checkCancelled();
                if (Thread.currentThread() == owner) throw new AssertionError("Comparison ran on owner");
                return index == 0 ? "\r\n" : "\n";
            }
        });
        var metadata = new DocumentFileMetadata(StandardCharsets.UTF_8, BomKind.NONE, "\n", separators);
        return DocumentLoad.fromSource(binding.resource(), lines, metadata, binding.baseline(), binding.disposition());
    }

    private record Fixture(MemoryDocumentStorage storage, FrozenDocumentSession frozen) {}

    private static final class WorkerOnlyLines implements ImmutableLineSource {
        private final Thread owner = Thread.currentThread();
        private final List<String> lines;
        private long retained;
        private final long content;
        private int reads;
        private int releases;
        private WorkerOnlyLines(List<String> lines) { this(lines, 1024, 1024); }
        private WorkerOnlyLines(List<String> lines, long retained, long content) {
            this.lines = List.copyOf(lines); this.retained = retained; this.content = content;
        }
        @Override public int lineCount() { return lines.size(); }
        @Override public long retainedBytes() { return retained; }
        @Override public long retainedContentBytes() { return content; }
        @Override public void releaseRebuildableCaches() { releases++; retained = content; }
        @Override public ImmutableText lineText(int line) { throw new AssertionError("Owner read provider text"); }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
            operation.checkCancelled();
            if (Thread.currentThread() == owner) throw new AssertionError("Comparison ran on owner");
            reads++;
            return ImmutableText.of(lines.get(line));
        }
    }

    private static <T> T worker(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        Thread thread = new Thread(task);
        thread.start();
        thread.join(5000);
        assertFalse(thread.isAlive());
        try { return task.get(); }
        catch (java.util.concurrent.ExecutionException failure) {
            if (failure.getCause() instanceof Exception exception) throw exception;
            throw (Error) failure.getCause();
        }
    }
}
