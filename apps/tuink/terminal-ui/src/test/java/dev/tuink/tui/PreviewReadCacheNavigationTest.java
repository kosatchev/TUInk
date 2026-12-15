package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextChunkCursor;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;
import java.nio.CharBuffer;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class PreviewReadCacheNavigationTest {
    @Test
    void distantHorizontalViewportKeepsEveryRowCorrectForLongerShorterAndUnicodeLinesWithoutWholeReads() throws Exception {
        int left = 1_100_000, width = 80;
        List<String> rows = List.of("a".repeat(2_000_000) + "target-end",
            "ab\t界👩‍💻é🇫🇷क्ष ".repeat(160_000) + "unicode-end", "short\t界é", "");
        var source = new Rows(rows, false, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, rows.size(), left, width, -1, -1);
            PreviewReadCacheTest.await(cache, () -> allReady(cache, text, rows.size(), left, width));
            for (int row = 0; row < rows.size(); row++) assertEquals(
                new LogTailView.LineGeometry(rows.get(row)).visible(left, width),
                cache.geometry(text, row, left, width).visible(left, width), "row " + row);
            assertFalse(cache.endKnown(text, 0), "a horizontal window must not invent EOF");
            assertFalse(cache.complete(text, 0));
            assertTrue(cache.sourceLength(text, 0) > left, "selection uses original absolute source offsets");
            assertTrue(cache.sourceLength(text, 0) < rows.getFirst().length());
            int visibleOffset = cache.geometry(text, 0, left, width).visible(left, width).glyphs().getFirst().from();
            assertTrue(cache.hasOffset(text, 0, visibleOffset));
            int retainedOrigin = cache.geometry(text, 0, left, width).sourceOffset();
            assertTrue(retainedOrigin > 0);
            assertFalse(cache.hasOffset(text, 0, retainedOrigin),
                "moving left at the retained origin must request preceding source text, not stick at that grapheme");
            assertFalse(cache.hasOffset(text, 0, 0));
            assertFalse(cache.hasOffset(text, 0, Integer.MAX_VALUE));
            assertTrue(cache.endKnown(text, 2), "a short row beyond the global viewport has a proven real EOF");
            assertEquals(rows.get(2).length(), cache.sourceLength(text, 2));
            assertEquals(0, source.fullReads.get());
            assertTrue(cache.retainedUtf16Units() < 4 * 32_768L);

            int cursors = source.opened.get();
            cache.prepare(text, 0, rows.size(), left, width, -1, -1);
            assertFalse(cache.busy(), "the same middle window is already prepared");
            assertEquals(cursors, source.opened.get());
            cache.prepare(text, 0, rows.size(), left + 4, width, -1, -1);
            PreviewReadCacheTest.await(cache, () -> allReady(cache, text, rows.size(), left + 4, width));
            assertEquals(cursors, source.opened.get(), "small horizontal moves reuse the retained window");
            for (int row = 0; row < rows.size(); row++) assertEquals(
                new LogTailView.LineGeometry(rows.get(row)).visible(left + 4, width),
                cache.geometry(text, row, left + 4, width).visible(left + 4, width));

            cache.prepare(text, 0, rows.size(), left + 4, width, 0, Integer.MAX_VALUE);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, left + 4, width) >= 0);
            assertEquals(rows.getFirst().length(), cache.sourceLength(text, 0), "End still establishes the complete source length");
            assertTrue(cache.hasOffset(text, 0, Integer.MAX_VALUE));
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test
    void aNarrowerEndSeekReusesTextButComputesItsOwnPosition() throws Exception {
        String line = "x".repeat(100_000);
        var source = new Rows(List.of(line), false, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            int end = Integer.MAX_VALUE;
            cache.prepare(text, 0, 1, 0, 80, 0, end);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, end, 0, 80) >= 0);
            int left = cache.suggestedLeft(text, 0, end, 0, 80);
            assertEquals(-1, cache.suggestedLeft(text, 0, end, left - 1, 80));
            assertEquals(-1, cache.suggestedLeft(text, 0, end, left, 40));
            cache.prepare(text, 0, 1, left, 40, 0, end);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, end, left, 40) >= 0);
            assertEquals(line.length() - 39, cache.suggestedLeft(text, 0, end, left, 40));
            assertEquals(1, source.opened.get());
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test
    void navigationReusesPreparedTextWhileTheCopyOwnsThePendingRead() throws Exception {
        var source = new BlockingRows(List.of("a".repeat(1_500_000)));
        var text = PreviewReadCacheTest.ready(source);
        try (var original = new PreviewReadCache()) {
            original.prepare(text, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(original, () -> original.geometry(text, 0, 0, 80) != null);
            original.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
            assertTrue(source.entered.await(2, TimeUnit.SECONDS));
            try (var viewport = original.fork()) {
                viewport.prepare(text, 0, 1, 0, 80, -1, -1);
                assertFalse(viewport.busy());
                assertSame(original.line(text, 0), viewport.line(text, 0));
                assertEquals(original.retainedUtf16Units(), viewport.retainedUtf16Units());
                source.release.countDown();
                PreviewReadCacheTest.await(original, () -> original.endKnown(text, 0));
                assertFalse(viewport.endKnown(text, 0));
                assertNotNull(viewport.geometry(text, 0, 0, 80));
                assertEquals(1, source.opened.get());
                assertFalse(source.cancelled);
            }
        } finally { source.release.countDown(); }
    }

    @Test
    void homeCancelsOnlyTheObsoleteWorkWithoutInterruptingTheSharedSource() throws Exception {
        var source = new BlockingRows(List.of("ab\t界é ".repeat(300_000)));
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
            cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1);
            assertTrue(source.entered.await(2, TimeUnit.SECONDS));
            cache.prepare(text, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> !cache.busy());
            assertNull(cache.failure(), "cooperative cancellation is not a read error");
            assertTrue(source.cancelled);
            assertFalse(source.interrupted);
            assertEquals(1, source.closed.get());
            assertEquals(0, source.fullReads.get());
            assertEquals(new LogTailView.LineGeometry(source.rows.getFirst()).visible(0, 80),
                cache.geometry(text, 0, 0, 80).visible(0, 80));
            assertEquals(1, cache.retainedSourceCount());
        } finally { source.release.countDown(); }
    }

    @Test
    void repeatedFramesForTheSamePendingViewportDoNotCancelItsPreparation() throws Exception {
        var source = new BlockingRows(List.of("a".repeat(1_500_000)));
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1);
            assertTrue(source.entered.await(2, TimeUnit.SECONDS));
            for (int repeat = 0; repeat < 20; repeat++) cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1);
            source.release.countDown();
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 1_100_000, 80) != null);
            assertFalse(source.cancelled);
            assertFalse(source.interrupted);
            assertEquals(1, source.opened.get());
        } finally { source.release.countDown(); }
    }

    @Test
    void oversizedGraphemesRetainTheCanonicalFallback() throws Exception {
        String line = "a".repeat(1_100_000) + "e" + "́".repeat(70_000) + "z";
        var source = new Rows(List.of(line), true, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 1_100_000, 80) != null);
            assertTrue(cache.complete(text, 0));
            assertEquals(1, source.fullReads.get());
            assertEquals(new LogTailView.LineGeometry(line).visible(1_100_000, 80),
                cache.geometry(text, 0, 1_100_000, 80).visible(1_100_000, 80));
        }
    }

    @Test
    void searchNeverTreatsAMiddleWindowAsAWholeLine() throws Exception {
        var source = new Rows(List.of("a".repeat(1_500_000) + "z"), true, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 1_100_000, 80) != null);
            assertFalse(cache.highlightSafe(text, 0, 1_100_080, 4, false));
            cache.prepare(text, 0, 1, 1_100_000, 80, -1, -1, false, 4);
            PreviewReadCacheTest.await(cache, () -> cache.complete(text, 0));
            assertEquals(1, source.fullReads.get());
        }
    }

    private static boolean allReady(PreviewReadCache cache, AvailableText text, int rows, int left, int width) {
        for (int row = 0; row < rows; row++) if (cache.geometry(text, row, left, width) == null) return false;
        return true;
    }

    private static class Rows implements PrefixLineSource {
        final List<String> rows;
        final boolean fullAllowed;
        final int chunkUnits;
        final AtomicInteger fullReads = new AtomicInteger(), opened = new AtomicInteger(), closed = new AtomicInteger();
        final AtomicLong chunksRead = new AtomicLong();
        Rows(List<String> rows, boolean fullAllowed, int chunkUnits) {
            this.rows = rows; this.fullAllowed = fullAllowed; this.chunkUnits = chunkUnits;
        }
        @Override public int lineCount() { return rows.size(); }
        @Override public long utf16Length() { return rows.stream().mapToLong(String::length).sum(); }
        @Override public ImmutableText lineText(int row) { throw new AssertionError("No owner import"); }
        @Override public ImmutableText readLine(int row, TextReadOperation operation) throws IOException {
            operation.checkCancelled(); fullReads.incrementAndGet();
            assertTrue(fullAllowed, "plain navigation must not read whole lines");
            return ImmutableText.of(rows.get(row));
        }
        @Override public LinePrefix readLinePrefix(int row, int maximum, TextReadOperation operation) throws IOException {
            operation.checkCancelled(); String line = rows.get(row); int end = Math.min(maximum, line.length());
            if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end++;
            return new LinePrefix(ImmutableText.of(line.substring(0, end)), end == line.length());
        }
        void beforeNext(TextReadOperation operation) throws IOException { operation.checkCancelled(); }
        @Override public TextChunkCursor openLineChunks(int row, int maximum, TextReadOperation operation) {
            opened.incrementAndGet(); String line = rows.get(row);
            return new TextChunkCursor() {
                final char[] borrowed = new char[Math.min(chunkUnits, maximum) + 1];
                int start, end;
                boolean done;
                CharSequence text;
                @Override public boolean next() throws IOException {
                    beforeNext(operation);
                    if (done) return false;
                    start = end; end = Math.min(line.length(), start + borrowed.length - 1);
                    if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end++;
                    line.getChars(start, end, borrowed, 0); text = CharBuffer.wrap(borrowed, 0, end - start);
                    chunksRead.incrementAndGet(); done = end == line.length(); return true;
                }
                @Override public int startUtf16() { return start; }
                @Override public CharSequence text() { return text; }
                @Override public boolean complete() { return done; }
                @Override public void close() { closed.incrementAndGet(); }
            };
        }
    }

    private static final class BlockingRows extends Rows {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        volatile boolean cancelled, interrupted;
        BlockingRows(List<String> rows) { super(rows, false, 8192); }
        @Override void beforeNext(TextReadOperation operation) throws IOException {
            entered.countDown();
            while (release.getCount() != 0) {
                interrupted |= Thread.currentThread().isInterrupted();
                try { operation.checkCancelled(); }
                catch (java.io.InterruptedIOException stop) { cancelled = true; throw stop; }
                try { release.await(1, TimeUnit.MILLISECONDS); }
                catch (InterruptedException stop) { interrupted = true; throw new IOException(stop); }
            }
            super.beforeNext(operation);
        }
    }
}
