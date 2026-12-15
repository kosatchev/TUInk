package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextChunkCursor;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.command.TuinkCommand;
import java.io.IOException;
import java.nio.CharBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class EndLineWindowTest {
    @Test void anAsciiChunkKeepsItsLastUnitForAFollowingCombiningMarkAndOriginalTabStops() throws Exception {
        for (String line : List.of("x".repeat(8191) + "é" + "z".repeat(20_000),
            "x\t".repeat(8192) + "é" + "z\t".repeat(10_000))) {
            var source = new Chunks(line, false, 8192);
            var text = PreviewReadCacheTest.ready(source);
            try (var cache = new PreviewReadCache()) {
                cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
                PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
                var expected = new LogTailView.LineGeometry(line);
                int left = cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80);
                assertEquals(expected.visualWidth() - 80 + 1, left);
                assertEquals(expected.visible(left, 80), cache.geometry(text, 0, left, 80).visible(left, 80));
                assertEquals(0, source.fullReads.get());
            }
        }
    }

    @Test void boundedEndKeepsExactUnicodeTabsAndSourceCoordinatesAcrossBorrowedChunkBoundaries() throws Exception {
        for (String line : List.of("a".repeat(1 << 20),
            ("a\t界👩‍💻é🇫🇷क्ष ").repeat(4000) + "end\t👩‍💻")) {
            var source = new Chunks(line, false, 17);
            var text = PreviewReadCacheTest.ready(source);
            try (var cache = new PreviewReadCache()) {
                cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
                PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
                int left = cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80);
                var expected = new LogTailView.LineGeometry(line);
                assertEquals(expected.visualWidth() - 80 + 1, left);
                var actual = cache.geometry(text, 0, left, 80);
                assertEquals(expected.visible(left, 80), actual.visible(left, 80));
                assertEquals(line.length(), cache.sourceLength(text, 0));
                assertTrue(cache.endKnown(text, 0));
                assertFalse(cache.complete(text, 0));
                assertTrue(cache.hasOffset(text, 0, Integer.MAX_VALUE));
                assertFalse(cache.hasOffset(text, 0, 0));
                assertTrue(cache.line(text, 0).length() < 32_768);
                assertEquals(line.length(), actual.offsetForVisualColumn(Integer.MAX_VALUE,
                    dev.tuiframe.text.TerminalText.Bias.NEAREST));
                assertEquals(0, source.fullReads.get());
                assertEquals(1, source.closed.get());

                cache.prepare(text, 0, 1, left - 4, 80, -1, -1);
                PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, left - 4, 80) != null);
                assertEquals(expected.visible(left - 4, 80), cache.geometry(text, 0, left - 4, 80).visible(left - 4, 80));
                assertEquals(1, source.closed.get(), "the first small Left after End must reuse its overscan");

                cache.prepare(text, 0, 1, 0, 80, -1, -1);
                PreviewReadCacheTest.await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
                assertEquals(expected.visible(0, 80), cache.geometry(text, 0, 0, 80).visible(0, 80));
                assertEquals(0, source.fullReads.get(), "Home must return through the bounded prefix path");
            }
        }
    }

    @Test void verticalSelectionBeyondAShorterRowCanSeekItsKnownEndWithoutReadingTheWholeLine() throws Exception {
        String line = "x".repeat(1_100_000) + "😀";
        var source = new Chunks(line, false, 8192);
        var text = PreviewReadCacheTest.ready(source);
        int farColumn = 2_200_000;
        try (var cache = new PreviewReadCache()) {
            // The preferred column is past the line end. The first read finds the length but has no visible text.
            cache.prepare(text, 0, 1, farColumn, 80, -1, -1);
            PreviewReadCacheTest.await(cache, () -> cache.endKnown(text, 0));
            int end = cache.sourceLength(text, 0);
            assertEquals(line.length(), end);
            cache.prepare(text, 0, 1, farColumn, 80, 0, end);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, end, farColumn, 80) >= 0);
            int left = cache.suggestedLeft(text, 0, end, farColumn, 80);
            assertEquals(end - 2, cache.geometry(text, 0, left, 80).previousBoundary(end));
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test void anOversizedUnfinishedClusterUsesTheExactFullLineFallback() throws Exception {
        String line = "a".repeat(20_000) + "e" + "́".repeat(70_000) + "z";
        var source = new Chunks(line, true, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
            assertEquals(1, source.fullReads.get());
            assertTrue(cache.complete(text, 0));
            int left = cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80);
            assertEquals(new LogTailView.LineGeometry(line).visible(left, 80),
                cache.geometry(text, 0, left, 80).visible(left, 80));
        }
    }

    @Test void searchAfterBoundedEndWaitsForCanonicalSourceInsteadOfSearchingTheSuffixAsAWholeLine() throws Exception {
        String line = "a".repeat(1 << 20) + "b";
        var source = new Chunks(line, true, 8192);
        var text = PreviewReadCacheTest.ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
            PreviewReadCacheTest.await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80) >= 0);
            int left = cache.suggestedLeft(text, 0, Integer.MAX_VALUE, 0, 80);
            assertFalse(cache.highlightSafe(text, 0, line.length(), 4, false));
            cache.prepare(text, 0, 1, left, 80, -1, -1, false, 4);
            PreviewReadCacheTest.await(cache, () -> cache.complete(text, 0));
            assertEquals(1, source.fullReads.get());
            assertEquals(line, cache.line(text, 0).toString());
        }
    }

    @Test void selectionEndAndPreviousGraphemeKeepOriginalOffsetsAfterAWindowedSeek() throws Exception {
        String line = "ab\t界é🇫🇷 ".repeat(3000) + "👩‍💻";
        var source = new Chunks(line, true, 19);
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(source, 300_000, 300_000, "UTF-8", 1, 1, true));
            awaitFrame(view, frame -> !frame.rows().isEmpty() && frame.rows().getFirst().text() != null);
            view.navigate(TuinkCommand.CURSOR_SELECT_END);
            var frame = awaitFrame(view, prepared -> prepared.left() > 0 && !prepared.rows().getFirst().clipped());
            assertEquals(Integer.MAX_VALUE, frame.selection().lastOffset(), "selection retains its End sentinel until movement");
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            frame = awaitFrame(view, prepared -> prepared.selection().lastOffset() < line.length());
            int last = new LogTailView.LineGeometry(line).previousBoundary(line.length());
            assertEquals(last, frame.selection().lastOffset());
            assertEquals(0, source.fullReads.get(), "moving inside the retained suffix must not import the whole line");
            assertEquals(line.substring(0, last), frame.selection().selectedText(
                new StorageOperation(StorageOperation.Phase.STAGING), 1 << 20));
        }
    }

    private static OpeningPreviewView.Frame awaitFrame(OpeningPreviewView view,
        java.util.function.Predicate<OpeningPreviewView.Frame> complete) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (true) {
            view.collect();
            var frame = view.prepare(new Rect(0, 0, 80, 1));
            if (complete.test(frame)) return frame;
            assertTrue(System.nanoTime() < deadline, "End viewport was not prepared");
            Thread.sleep(1);
        }
    }

    private static final class Chunks implements PrefixLineSource {
        private final String line;
        private final boolean fullAllowed;
        private final int chunkUnits;
        private final Thread owner = Thread.currentThread();
        final AtomicInteger fullReads = new AtomicInteger(), closed = new AtomicInteger();
        Chunks(String line, boolean fullAllowed, int chunkUnits) {
            this.line = line; this.fullAllowed = fullAllowed; this.chunkUnits = chunkUnits;
        }
        @Override public int lineCount() { return 1; }
        @Override public long utf16Length() { return line.length(); }
        @Override public ImmutableText lineText(int row) { throw new AssertionError("No owner import"); }
        @Override public ImmutableText readLine(int row, TextReadOperation operation) throws IOException {
            operation.checkCancelled();
            fullReads.incrementAndGet();
            assertTrue(fullAllowed, "End must remain bounded on this source");
            return ImmutableText.of(line);
        }
        @Override public LinePrefix readLinePrefix(int row, int maximum, TextReadOperation operation) throws IOException {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled();
            int end = Math.min(maximum, line.length());
            if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end++;
            return new LinePrefix(ImmutableText.of(line.substring(0, end)), end == line.length());
        }
        @Override public TextChunkCursor openLineChunks(int row, int maximum, TextReadOperation operation) {
            assertNotSame(owner, Thread.currentThread());
            return new TextChunkCursor() {
                private final char[] borrowed = new char[Math.min(maximum, chunkUnits) + 1];
                private int start, end;
                private CharSequence text;
                private boolean done;
                @Override public boolean next() throws IOException {
                    operation.checkCancelled();
                    if (done) return false;
                    start = end;
                    end = Math.min(line.length(), start + borrowed.length - 1);
                    if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) end++;
                    line.getChars(start, end, borrowed, 0);
                    text = CharBuffer.wrap(borrowed, 0, end - start);
                    done = end == line.length();
                    return true;
                }
                @Override public int startUtf16() { return start; }
                @Override public CharSequence text() { return text; }
                @Override public boolean complete() { return done; }
                @Override public void close() { closed.incrementAndGet(); }
            };
        }
    }
}
