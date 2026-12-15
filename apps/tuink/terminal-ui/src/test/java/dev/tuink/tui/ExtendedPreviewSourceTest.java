package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.document.*;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.nio.CharBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ExtendedPreviewSourceTest {
    @Test void slicedPrefixOnlyProvidersKeepTheirBoundedReadPath() throws Exception {
        var reads = new AtomicInteger();
        var provider = new PrefixLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("No full provider import"); }
            @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation) {
                throw new AssertionError("A prefix-only provider must retain its bounded prefix reader through slices");
            }
            @Override public LinePrefix readLinePrefix(int line, int maximum, TextReadOperation operation) {
                assertEquals(1, line); reads.incrementAndGet(); return new LinePrefix(ImmutableText.of("ab"), true);
            }
        };
        var source = new ExtendedPreviewSource(ImmutableLineSources.slice(provider, 1, 2), "bcdef", 1);
        var prefix = source.readLinePrefix(0, 4, StorageOperation.untracked());
        assertEquals("abcd", prefix.text().toString()); assertFalse(prefix.complete());
        assertEquals(1, reads.get());
    }

    @Test void countingBorrowsTheJoinedLineWithoutImportingOrMaterializingIt() throws Exception {
        var base = new Streaming("a".repeat(1 << 20) + "A");
        var source = new ExtendedPreviewSource(base, "AB tail", 1);
        var count = CompletableFuture.supplyAsync(() -> {
            var operation = StorageOperation.untracked();
            var counter = SearchMatcher.compile("AB", SearchOptions.DEFAULT).lineCounter();
            try (var lines = source.openLineCursor(0, 1, operation)) {
                assertTrue(lines.next());
                long result = counter.count(lines.line(), SearchOperationContext.cancellable(8_000_000, () -> false));
                assertFalse(lines.next());
                return result;
            } catch (IOException failure) { throw new AssertionError(failure); }
        }).get(5, TimeUnit.SECONDS);
        assertEquals(1L, count);
        assertEquals(1, base.lineCursors.get());
        assertEquals(0, base.prefixReads.get());
    }

    @Test void homeAndEndKeepBoundedWindowsAndAvoidFullProviderReads() throws Exception {
        String head = "a".repeat(1 << 20) + "A", suffix = "b".repeat(100_000) + "🙂";
        var base = new Streaming(head);
        var source = new ExtendedPreviewSource(base, "A" + suffix, 1);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
            assertTrue(cache.line(text, 0).length() < 32_768);
            assertEquals(0, base.chunksClosed.get(), "Home uses the provider's bounded prefix reader");

            cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
            assertEquals(head.length() + suffix.length(), cache.sourceLength(text, 0));
            assertTrue(cache.line(text, 0).length() < 32_768);
            assertTrue(cache.line(text, 0).toString().endsWith("🙂"));
            assertEquals(1, base.chunksClosed.get(), "The base cursor closes exactly once before the tail is consumed");
            int left = cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80);
            cache.prepare(text, 0, 1, left - 1, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, left - 1, 80) != null);
            assertEquals(1, base.chunksClosed.get(), "Left after End must retain the prepared suffix");
            cache.prepare(text, 0, 1, 0, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
            assertTrue(base.prefixReads.get() >= 2);
            assertTrue(cache.line(text, 0).length() < 32_768);
        }
    }

    @Test void boundedPrefixesAndChunksKeepUtf16PositionsAcrossTheJoin() throws Exception {
        var source = new ExtendedPreviewSource(new Streaming("ab"), "bc🙂d", 1);
        CompletableFuture.runAsync(() -> {
            var operation = StorageOperation.untracked();
            try {
                assertEquals("abc", source.readLinePrefix(0, 3, operation).text().toString());
                var clipped = source.readLinePrefix(0, 4, operation);
                assertEquals("abc🙂", clipped.text().toString()); assertFalse(clipped.complete());
                var complete = source.readLinePrefix(0, 6, operation);
                assertEquals("abc🙂d", complete.text().toString()); assertTrue(complete.complete());
                var result = new StringBuilder();
                try (var chunks = source.openLineChunks(0, 1, operation)) {
                    while (chunks.next()) {
                        assertEquals(result.length(), chunks.startUtf16());
                        assertTrue(chunks.text().length() <= 2);
                        result.append(chunks.text());
                        assertEquals(result.length() == 6, chunks.complete());
                    }
                }
                assertEquals("abc🙂d", result.toString());
            } catch (IOException failure) { throw new AssertionError(failure); }
        }).get(5, TimeUnit.SECONDS);
    }

    @Test void cancellationStillStopsTheJoinedChunkReader() throws Exception {
        var base = new Streaming("a".repeat(10_000));
        var source = new ExtendedPreviewSource(base, "ab", 1);
        CompletableFuture.runAsync(() -> {
            var operation = StorageOperation.untracked();
            try (var chunks = source.openLineChunks(0, 17, operation)) {
                assertTrue(chunks.next()); operation.requestCancellation();
                assertThrows(java.io.InterruptedIOException.class, chunks::next);
            } catch (IOException failure) { throw new AssertionError(failure); }
        }).get(5, TimeUnit.SECONDS);
        assertEquals(1, base.chunksClosed.get());
    }

    private static final class Streaming implements PrefixLineSource {
        final String value;
        final Thread owner = Thread.currentThread();
        final AtomicInteger lineCursors = new AtomicInteger(), prefixReads = new AtomicInteger(), chunksClosed = new AtomicInteger();
        Streaming(String value) { this.value = value; }
        @Override public int lineCount() { return 1; }
        @Override public long utf16Length() { return value.length(); }
        @Override public ImmutableText lineText(int line) { throw new AssertionError("No full-line import on the owner"); }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) { throw new AssertionError("No full provider read"); }
        @Override public LinePrefix readLinePrefix(int line, int maximum, TextReadOperation operation) throws IOException {
            assertNotSame(owner, Thread.currentThread()); operation.checkCancelled(); prefixReads.incrementAndGet();
            int end = Math.min(value.length(), maximum);
            if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end++;
            return new LinePrefix(ImmutableText.of(value.substring(0, end)), end == value.length());
        }
        @Override public TextLineCursor openLineCursor(int first, int count, TextReadOperation operation) {
            assertNotSame(owner, Thread.currentThread()); lineCursors.incrementAndGet();
            return new TextLineCursor() {
                boolean read;
                @Override public boolean next() throws IOException { operation.checkCancelled(); if (read) return false; read = true; return true; }
                @Override public int lineNumber() { return 0; }
                @Override public CharSequence line() {
                    return new CharSequence() {
                        public int length() { return value.length(); }
                        public char charAt(int at) { return value.charAt(at); }
                        public CharSequence subSequence(int from, int to) { return CharBuffer.wrap(value, from, to); }
                        public String toString() { throw new AssertionError("Borrowed lines must not be materialized for counting"); }
                    };
                }
                @Override public void close() {}
            };
        }
        @Override public TextChunkCursor openLineChunks(int line, int maximum, TextReadOperation operation) {
            assertNotSame(owner, Thread.currentThread());
            return new TextChunkCursor() {
                final char[] buffer = new char[Math.min(maximum, 8192) + 1];
                int start, end;
                boolean done;
                @Override public boolean next() throws IOException {
                    operation.checkCancelled(); if (done) return false; start = end;
                    end = Math.min(value.length(), start + buffer.length - 1);
                    if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end++;
                    value.getChars(start, end, buffer, 0); done = end == value.length(); return true;
                }
                @Override public int startUtf16() { return start; }
                @Override public CharSequence text() { return CharBuffer.wrap(buffer, 0, end - start); }
                @Override public boolean complete() { return done; }
                @Override public void close() { chunksClosed.incrementAndGet(); }
            };
        }
    }
}
