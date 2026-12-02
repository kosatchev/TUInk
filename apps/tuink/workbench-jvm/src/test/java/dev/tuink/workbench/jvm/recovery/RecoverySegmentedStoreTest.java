package dev.tuink.workbench.jvm.recovery;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.Position;
import dev.tuink.core.RecoverySnapshot;
import dev.tuink.core.ViewportState;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoverySegmentedStoreTest {
    @TempDir Path temporary;

    @Test
    void publishesSmallManifestsAndReusesBasesAcrossAutosaveAndRestore() throws Exception {
        Path directory = temporary.resolve("recovery");
        var original = new RecoverySegmentsTest.CountingSource("\uFEFFone", "two", "three", "");
        var change = new RecoverySegmentsTest.CountingSource("changed");
        ImmutableLineSource edited = RecoverySegmentsTest.composite(List.of(new ImmutableLineSource.Span(original, 0, 1),
            new ImmutableLineSource.Span(change, 0, 1), new ImmutableLineSource.Span(original, 2, 2)));
        List<String> endings = List.of("\r\n", "\r", "\n");
        RecoverySnapshot last;
        try (RecoveryStore store = new RecoveryStore(directory)) {
            store.save("draft", snapshot(original, endings));
            store.save("draft", snapshot(edited, endings));
            store.save("draft", snapshot(edited, endings));
            assertEquals(1, original.exports.get());
            assertEquals(1, change.exports.get());
            assertEquals("9", metadata(directory, "draft").getProperty("format"));
            assertEquals(2, RecoverySegmentsTest.blobCount(directory.resolve("draft.blobs"), ".text"));
            RecoveryStore.DiscoveryResult discovery = store.discover();
            assertTrue(discovery.skipped().isEmpty());
            last = discovery.entries().getFirst().snapshot();
            assertEquals(List.of("\uFEFFone", "changed", "three", ""), RecoverySegmentsTest.workerLines(last.source()));
            assertEquals(endings, last.fileMetadata().lineSeparators());
            store.save("draft", last);
            assertEquals(2, RecoverySegmentsTest.blobCount(directory.resolve("draft.blobs"), ".text"));
            store.delete("draft");
            assertFalse(Files.exists(directory.resolve("draft.blobs")));
        }
        assertEquals(List.of("\uFEFFone", "changed", "three", ""), RecoverySegmentsTest.workerLines(last.source()),
            "a restored editor must own private text, independent of recovery retention");
    }

    @Test
    void releaseAndCloseDoNotWaitForStreamingButKeepLeaseUntilWorkerFinishes() throws Exception {
        for (boolean close : List.of(false, true)) {
            Path directory = temporary.resolve(close ? "closed" : "released");
            RecoveryStore owner = new RecoveryStore(directory);
            try (RecoveryStore contender = new RecoveryStore(directory)) {
                BlockingSource source = new BlockingSource();
                RecoverySnapshot snapshot = snapshot(source, List.of());
                ExecutorService executor = Executors.newSingleThreadExecutor();
                try {
                    Future<?> pending = executor.submit(() -> { owner.save("draft", snapshot); return null; });
                    assertTrue(source.entered.await(5, TimeUnit.SECONDS));
                    assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                        if (close) owner.close(); else owner.release("draft");
                    });
                    assertThrows(IOException.class, () -> contender.save("draft", legacySnapshot()));
                    source.proceed.countDown();
                    ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> pending.get(5, TimeUnit.SECONDS));
                    assertInstanceOf(InterruptedIOException.class, failure.getCause());
                    assertFalse(Files.exists(directory.resolve("draft.meta.properties")));
                    contender.save("draft", legacySnapshot());
                    assertEquals("8", metadata(directory, "draft").getProperty("format"));
                } finally {
                    source.proceed.countDown(); executor.shutdownNow(); owner.close();
                }
            }
        }
    }

    @Test
    void deleteDuringStreamingLeavesNoResurrectedSnapshotOrOrphanBlobs() throws Exception {
        Path directory = temporary.resolve("deleted");
        try (RecoveryStore owner = new RecoveryStore(directory); RecoveryStore other = new RecoveryStore(directory)) {
            owner.save("draft", snapshot(new RecoverySegmentsTest.CountingSource("old"), List.of()));
            BlockingSource source = new BlockingSource();
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<?> pending = executor.submit(() -> { owner.save("draft", snapshot(source, List.of())); return null; });
                assertTrue(source.entered.await(5, TimeUnit.SECONDS));
                assertTimeoutPreemptively(Duration.ofSeconds(1), () -> owner.delete("draft"));
                assertTrue(other.discover().entries().isEmpty());
                assertThrows(IOException.class, () -> other.save("draft", legacySnapshot()));
                source.proceed.countDown();
                assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
                assertFalse(Files.exists(directory.resolve("draft.meta.properties")));
                assertFalse(Files.exists(directory.resolve("draft.delete.properties")));
                assertFalse(Files.exists(directory.resolve("draft.blobs")));
                other.save("draft", legacySnapshot());
            } finally { source.proceed.countDown(); executor.shutdownNow(); }
        }
    }

    @Test
    void readsLegacyFormatEightAndCollectsAnUnpublishedFirstSaveAfterRestart() throws Exception {
        Path directory = temporary.resolve("legacy");
        try (RecoveryStore store = new RecoveryStore(directory)) {
            store.save("old", legacySnapshot());
        }
        Path orphan = directory.resolve("orphan.blobs");
        Files.createDirectories(orphan);
        Files.writeString(orphan.resolve("0123456789abcdef0123456789abcdef.text"), "unfinished");
        try (RecoveryStore store = new RecoveryStore(directory)) {
            var discovered = store.discover();
            assertTrue(discovered.skipped().isEmpty());
            assertEquals(1, discovered.entries().size());
            assertEquals(legacySnapshot().lines(), discovered.entries().getFirst().snapshot().lines());
            assertFalse(Files.exists(orphan));
        }
    }

    @Test
    void failedMetadataPublicationKeepsThePriorGenerationReadable() throws Exception {
        Path directory = temporary.resolve("failed");
        RecoveryStore.PublicationFiles publication = new RecoveryStore.PublicationFiles() {
            int metadataCommits;
            @Override public void publish(Path staged, Path target) throws IOException {
                if (target.toString().endsWith(".meta.properties") && ++metadataCommits == 2) {
                    throw new IOException("injected metadata failure");
                }
                RecoveryStore.PublicationFiles.super.publish(staged, target);
            }
        };
        try (RecoveryStore store = new RecoveryStore(directory, publication)) {
            store.save("draft", snapshot(new RecoverySegmentsTest.CountingSource("before"), List.of()));
            assertThrows(IOException.class,
                () -> store.save("draft", snapshot(new RecoverySegmentsTest.CountingSource("after"), List.of())));
            var restored = store.discover().entries().getFirst().snapshot();
            assertEquals(List.of("before"), RecoverySegmentsTest.workerLines(restored.source()));
        }
    }

    @Test
    void cancellableMaterializationKeepsTheClaimAndPublishesAnImmediateImmutableEnvelope() throws Exception {
        Path directory = temporary.resolve("materialized");
        try (RecoveryStore owner = new RecoveryStore(directory); RecoveryStore peer = new RecoveryStore(directory)) {
            owner.save("draft", snapshot(new RecoverySegmentsTest.CountingSource("one", "two"), List.of("\r\n")));
            var pending = owner.discover().entries().getFirst();
            StorageOperation cancelled = StorageOperation.untracked();
            cancelled.requestCancellation();
            assertThrows(InterruptedIOException.class, () -> RecoveryStore.materialize(pending, cancelled));
            assertTrue(peer.discover().entries().isEmpty(), "canceling restore must retain the offered draft claim");
            var prepared = RecoveryStore.materialize(pending, StorageOperation.untracked());
            RecoverySnapshot captured = prepared.snapshot();
            owner.delete("draft");
            assertSame(captured, prepared.snapshot());
            assertEquals(List.of("one", "two"), RecoverySegmentsTest.workerLines(captured.source()));
            assertEquals(List.of("\r\n"), captured.fileMetadata().lineSeparators());
        }
    }

    private static RecoverySnapshot snapshot(ImmutableLineSource source, List<String> separators) throws IOException {
        return RecoverySnapshot.fromSourceForRead(source, new Position(0, 0), new ViewportState(0, 0, 0, 0),
            null, true, null, SaveDisposition.CREATE_NEW,
            DocumentFileMetadata.newDocument(source.lineCount()).withLineSeparators(LineSeparatorSequence.copyOf(separators)),
            null, Instant.ofEpochMilli(1000), StorageOperation.untracked());
    }

    private static RecoverySnapshot legacySnapshot() {
        return new RecoverySnapshot(List.of("legacy", "text"), new Position(0, 1),
            new ViewportState(0, 0, 0, 0), null, true, null, SaveDisposition.CREATE_NEW,
            DocumentFileMetadata.newDocument(2), null, Instant.ofEpochMilli(1000));
    }

    private static Properties metadata(Path directory, String id) throws IOException {
        Properties properties = new Properties();
        try (var input = Files.newInputStream(directory.resolve(id + ".meta.properties"))) { properties.load(input); }
        return properties;
    }

    private static final class BlockingSource extends RecoverySegmentsTest.CountingSource {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch proceed = new CountDownLatch(1);
        BlockingSource() { super("waiting"); }
        @Override public boolean writeCanonical(OutputStream output, int first, int count, boolean trailing,
            StorageOperation operation) throws IOException {
            entered.countDown();
            try { if (!proceed.await(5, TimeUnit.SECONDS)) throw new IOException("test worker was not released"); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new InterruptedIOException("test interrupted");
            }
            operation.checkCancelled();
            return super.writeCanonical(output, first, count, trailing, operation);
        }
    }
}
