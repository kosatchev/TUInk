package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedTextMetricsTest {
    @TempDir Path directory;

    @Test
    void diagnosticsObserveOwnerMissesWithoutReadingAndSeparateDetachedReads() throws Exception {
        DocumentLoad loaded = load(ResourceMode.AUTO);
        var source = loaded.source();
        var initial = metrics(loaded);
        long content = source.retainedContentBytes();
        assertEquals(ResourceMode.AUTO, initial.resourceMode());
        assertEquals(64 * 1024 * 1024L, initial.cacheTargetBytes());
        assertEquals(2, initial.decodedPages());
        assertTrue(initial.indexBytes() > 0);
        assertEquals(0, initial.interactiveMisses());
        var pending = assertThrows(TextReadPendingException.class, () -> source.lineText(20_000));
        var missed = metrics(loaded);
        assertEquals(initial.pageReadBytes(), missed.pageReadBytes());
        assertEquals(initial.decodedPages(), missed.decodedPages());
        assertEquals(1, missed.interactiveMisses());
        pending.work().read(StorageOperation.untracked());
        assertEquals("stable line " + "x".repeat(87), source.lineText(20_000).toString());
        var prepared = metrics(loaded);
        assertEquals(5, prepared.decodedPages());
        assertTrue(prepared.pageReadBytes() > missed.pageReadBytes());
        assertTrue(prepared.decodedUtf16Units() > missed.decodedUtf16Units());
        assertEquals(content, source.retainedContentBytes(), "Recoverable pages must not consume Undo admission");

        source.readLine(10_000, StorageOperation.untracked());
        var firstRead = metrics(loaded);
        source.readLine(10_000, StorageOperation.untracked());
        var repeated = metrics(loaded);
        assertEquals(prepared.workerMisses() + 1, firstRead.workerMisses());
        assertEquals(firstRead.workerHits() + 1, repeated.workerHits());
        assertEquals(firstRead.decodedPages(), repeated.decodedPages());
        assertEquals(initial.interactiveCacheBytes(), missed.interactiveCacheBytes());
        assertEquals(0, initial.interactiveMisses(), "An earlier immutable metrics snapshot must stay unchanged");
    }

    @Test
    void sequentialReadersKeepOnlyTwoSeparatePagesAndDoNotDisplaceTheViewport() throws Exception {
        DocumentLoad loaded = load(ResourceMode.MEMORY);
        var source = loaded.source();
        long viewport = metrics(loaded).interactiveCacheBytes();
        for (int line = 0; line < source.lineCount(); line += 600) {
            source.readLine(line, StorageOperation.untracked());
        }
        var scanned = metrics(loaded);
        assertEquals(viewport, scanned.interactiveCacheBytes());
        assertEquals("stable line " + "x".repeat(87), source.lineText(0).toString());
        assertTrue(scanned.streamingEvictions() > 0);
        assertTrue(scanned.streamingCacheBytes() <= scanned.cacheLimitBytes() / 2);
        assertEquals(0, scanned.interactiveEvictions());
        assertFalse(JvmDocumentStorage.cacheMetrics(ImmutableLineSources.fromStrings(List.of("resident"))).isPresent());
    }

    @Test
    void allModesKeepIdenticalFrozenContentAndReportTheirCapturedPolicy() throws Exception {
        for (ResourceMode mode : ResourceMode.values()) {
            var loaded = load(mode);
            assertEquals(mode, metrics(loaded).resourceMode());
            assertEquals(40_001, loaded.source().lineCount());
            assertEquals("stable line " + "x".repeat(87),
                loaded.source().readLine(25_000, StorageOperation.untracked()).toString());
            Files.writeString(directory.resolve("original.txt"), "outside edit");
            assertEquals("", loaded.source().readLine(40_000, StorageOperation.untracked()).toString());
        }
    }

    @Test
    void retiringDecodedCachesReleasesHeapWithoutReadingOrChangingTheFrozenSource() throws Exception {
        var loaded = load(ResourceMode.TIME);
        var source = loaded.source();
        source.readLine(20_000, StorageOperation.untracked());
        var before = metrics(loaded);
        Object identity = source.contentIdentity();
        long content = source.retainedContentBytes();
        assertTrue(before.interactiveCacheBytes() > 0);
        assertTrue(before.streamingCacheBytes() > 0);

        source.releaseRebuildableCaches();

        var retired = metrics(loaded);
        assertEquals(0, retired.interactiveCacheBytes());
        assertEquals(0, retired.streamingCacheBytes());
        assertEquals(before.pageReadBytes(), retired.pageReadBytes());
        assertEquals(before.decodedPages(), retired.decodedPages());
        assertEquals(content, source.retainedBytes());
        assertEquals(identity, source.contentIdentity());
        var missing = assertThrows(TextReadPendingException.class, () -> source.lineText(0));
        missing.work().read(StorageOperation.untracked());
        assertEquals("stable line " + "x".repeat(87), source.lineText(0).toString());
        assertEquals(40_001, source.lineCount());
    }

    private DocumentLoad load(ResourceMode mode) throws Exception {
        Path path = directory.resolve("original.txt");
        Files.writeString(path, ("stable line " + "x".repeat(87) + "\n").repeat(40_000));
        return PagedFileText.load(JvmDocumentStorage.resource(path), path, DocumentOpenMode.UTF_8,
            Files.size(path), StorageOperation.untracked(), directory.resolve("cache"), mode);
    }

    private static PagedTextMetrics metrics(DocumentLoad loaded) {
        return JvmDocumentStorage.cacheMetrics(loaded.source()).orElseThrow();
    }
}
