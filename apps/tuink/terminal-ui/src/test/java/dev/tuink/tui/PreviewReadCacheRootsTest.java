package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextChunkCursor;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import java.io.IOException;
import java.nio.CharBuffer;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PreviewReadCacheRootsTest {
    @Test void repeatedSnapshotsRetainOnlyCurrentHeadAndTailRootsIncludingIncompleteEndSuffixes() throws Exception {
        try (var cache = new PreviewReadCache(); var otherTab = new PreviewReadCache()) {
            var independent = PreviewReadCacheTest.ready(new Source("other-tab|" + "x".repeat(20_000), false));
            otherTab.prepare(independent, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(otherTab, () -> otherTab.geometry(independent, 0, 0, 80) != null);
            var independentGeometry = otherTab.geometry(independent, 0, 0, 80);
            for (int generation = 0; generation < 300; generation++) {
                String marker = "%03d".formatted(generation);
                var source = new Source("head-" + marker + "|" + "a".repeat(20_000) + "|end-" + marker, false);
                var ready = new DocumentReadyRange(source, 30_000, 60_000, "UTF-8", generation + 1, 1, false);
                var preview = new DocumentOpenPreview(List.of(), List.of("tail-" + marker), true, true,
                    "UTF-8", true, 60_000, false, false);
                var text = AvailableText.capture(preview, ready, null);
                int last = text.count() - 1;
                assertEquals("tail-" + marker, cache.line(text, last).toString());
                boolean end = generation % 2 == 0;
                cache.prepare(text, 0, 1, 0, 80, end ? 0 : -1, end ? Integer.MAX_VALUE : -1);
                if (end) {
                    PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
                    assertTrue(cache.line(text, 0).toString().endsWith("|end-" + marker));
                    assertTrue(cache.endKnown(text, 0));
                } else {
                    PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
                    assertTrue(cache.line(text, 0).toString().startsWith("head-" + marker + "|"));
                    assertFalse(cache.endKnown(text, 0));
                }
                assertFalse(cache.complete(text, 0), "prefix and suffix entries are both incomplete source text");
                assertEquals(0, source.fullReads.get());
                assertEquals(2, cache.retainedSourceCount(), "obsolete source indices must leave with their old entries");
                assertEquals((long) cache.line(text, 0).length() + cache.line(text, last).length(), cache.retainedUtf16Units());
                assertSame(independentGeometry, otherTab.geometry(independent, 0, 0, 80),
                    "each tab owns its cache and keeps its own current document");
            }
        }
    }

    @Test void anObsoleteWorkerCannotReinsertItsRootAfterTheSnapshotChanges() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var oldSource = new Source("old|" + "a".repeat(20_000), false);
        oldSource.entered = entered; oldSource.release = release;
        var oldText = PreviewReadCacheTest.ready(oldSource);
        var current = PreviewReadCacheTest.ready(new Source("new|" + "b".repeat(20_000), false));
        try (var cache = new PreviewReadCache()) {
            cache.prepare(oldText, 0, 1, 0, 80, -1, -1);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            cache.prepare(current, 0, 1, 0, 80, -1, -1);
            release.countDown();
            PreviewReadCacheTest.await(cache, () -> !cache.busy());
            assertEquals(0, cache.retainedSourceCount(), "late old results must not regain publication rights");
            assertEquals(0, cache.retainedUtf16Units());
            cache.prepare(current, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(current, 0, 0, 80) != null);
            assertEquals(1, cache.retainedSourceCount());
            assertTrue(cache.line(current, 0).toString().startsWith("new|"));
            assertNull(cache.line(oldText, 0));
        } finally { release.countDown(); }
    }

    @Test void aFarNumericOffsetOnANewRootKeepsTheCanonicalFullLineFallback() throws Exception {
        int target = 8 << 20;
        var source = new Source("a".repeat(target + 128) + "z", true);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, 0, target);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, target, 0, 80) >= 0);
            assertEquals(1, source.fullReads.get());
            assertTrue(cache.complete(text, 0));
            assertEquals(target - 80 / 3, cache.suggestedLeft(text, 0, target, 0, 80));
            assertEquals(target + 129, cache.sourceLength(text, 0));
        }
    }

    private static final class Source implements PrefixLineSource {
        private final String line;
        private final boolean fullAllowed;
        CountDownLatch entered, release;
        final AtomicInteger fullReads = new AtomicInteger();
        Source(String line, boolean fullAllowed) { this.line = line; this.fullAllowed = fullAllowed; }
        @Override public int lineCount() { return 1; }
        @Override public long utf16Length() { return line.length(); }
        @Override public ImmutableText lineText(int row) { throw new AssertionError("No owner import"); }
        @Override public ImmutableText readLine(int row, TextReadOperation operation) throws IOException {
            operation.checkCancelled(); fullReads.incrementAndGet();
            assertTrue(fullAllowed, "current prefixes and End suffixes must stay bounded");
            return ImmutableText.of(line);
        }
        @Override public LinePrefix readLinePrefix(int row, int maximum, TextReadOperation operation) throws IOException {
            if (entered != null) {
                entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Read not released"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException(interrupted); }
            }
            operation.checkCancelled();
            int end = Math.min(maximum, line.length());
            return new LinePrefix(ImmutableText.of(line.substring(0, end)), end == line.length());
        }
        @Override public TextChunkCursor openLineChunks(int row, int maximum, TextReadOperation operation) {
            return new TextChunkCursor() {
                private int start, end;
                private boolean emitted;
                @Override public boolean next() throws IOException {
                    operation.checkCancelled();
                    if (emitted && end == line.length()) return false;
                    start = end; end = Math.min(line.length(), end + maximum); emitted = true;
                    return true;
                }
                @Override public int startUtf16() { return start; }
                @Override public CharSequence text() { return CharBuffer.wrap(line, start, end); }
                @Override public boolean complete() { return end == line.length(); }
                @Override public void close() {}
            };
        }
    }
}
