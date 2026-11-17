package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.search.SearchOptions;
import dev.tuiframe.geometry.Rect;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class PreviewReadCacheTest {
    @Test void appendedOpaqueResidentSourcesKeepGeometryOnlyForEqualBoundedRows() {
        var initial = ready(new ResidentRows(List.of("first", "last")));
        var extended = ready(new ResidentRows(List.of("first", "last continued", "new")));
        var rewritten = ready(new ResidentRows(List.of("other", "last continued", "new")));
        var hugeRewrite = new ResidentRows(List.of("x".repeat(1 << 20), "new"));
        try (var cache = new PreviewReadCache()) {
            var text = cache.line(initial, 0);
            var geometry = cache.geometry(initial, 0, 0, 80);
            var last = cache.line(initial, 1);
            assertSame(text, cache.line(extended, 0));
            assertSame(geometry, cache.geometry(extended, 0, 0, 80));
            assertEquals("last continued", cache.line(extended, 1).toString());
            assertNotSame(last, cache.line(extended, 1), "the growing final row must be compared too");
            assertEquals("other", cache.line(rewritten, 0).toString());
            assertNotSame(geometry, cache.geometry(rewritten, 0, 0, 80));
            var before = ImmutableText.work();
            assertNull(cache.line(ready(hugeRewrite), 0));
            assertEquals(0, hugeRewrite.reads, "a formerly short row cannot admit an expensive replacement import");
            assertEquals(before, ImmutableText.work());
            var unknownRewrite = new ImmutableLineSource() {
                @Override public int lineCount() { return 1; }
                @Override public ImmutableText lineText(int line) {
                    throw new AssertionError("A prior short row cannot admit an unknown provider import");
                }
            };
            assertNull(cache.line(ready(unknownRewrite), 0));
        }
    }

    @Test void oneHugeResidentRowAmongEmptyRowsIsNeverImportedOnTheOwner() {
        var rows = new ArrayList<>(Collections.nCopies(10_000, ""));
        rows.set(9_999, "z".repeat(1 << 20));
        var text = ready(ImmutableLineSources.fromStringBacked(rows));
        try (var cache = new PreviewReadCache()) {
            var before = ImmutableText.work();
            assertNull(cache.line(text, 9_999));
            var after = ImmutableText.work();
            assertEquals(before.copiedCodeUnits(), after.copiedCodeUnits());
            assertEquals(before.allocatedNodes(), after.allocatedNodes());
            assertNotNull(cache.line(text, 0), "small resident rows must remain immediately available");
            assertTrue(cache.complete(text, 0));
        }
    }

    @Test void viewportUsesBoundedWorkerPrefixesInsteadOfImportingTwentyFourMegabyteLines() throws Exception {
        var source = new Prefixes(Collections.nCopies(48, "a".repeat(1 << 20)), false);
        var text = ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 24, 0, 100, -1, -1);
            await(cache, () -> cache.geometry(text, 23, 0, 100) != null);
            assertEquals(0, source.fullReads.get());
            assertEquals(24, source.requested.size());
            assertTrue(source.requested.stream().allMatch(units -> units <= 16_384));
            for (int row = 0; row < 24; row++) {
                assertFalse(cache.complete(text, row));
                assertFalse(cache.hasOffset(text, row, Integer.MAX_VALUE));
                assertTrue(cache.line(text, row).length() < 16_384);
                assertEquals(100, cache.geometry(text, row, 0, 100).visible(0, 100).glyphs().size());
            }
            cache.prepare(text, 24, 24, 0, 100, -1, -1);
            await(cache, () -> cache.geometry(text, 47, 0, 100) != null);
            assertEquals(0, source.fullReads.get());
            assertEquals(48, source.requested.size());
        }
    }

    @Test void aCombiningClusterCrossingThePrefixBoundaryIsCompletedBeforeItsCellIsPublished() throws Exception {
        String cluster = "e" + "\u0301".repeat(10_000);
        var source = new Prefixes(List.of(cluster + "a".repeat(1 << 20)), false);
        var text = ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 40, -1, -1);
            await(cache, () -> cache.geometry(text, 0, 0, 40) != null);
            var glyph = cache.geometry(text, 0, 0, 40).visible(0, 40).glyphs().getFirst();
            assertEquals(0, glyph.from());
            assertEquals(cluster.length(), glyph.to());
            assertEquals(dev.tuiframe.text.TerminalText.sanitizeGrapheme(cluster, 0, cluster.length()), glyph.display(),
                "oversized display payloads keep the terminal's existing sanitization limit");
            assertEquals(2, source.requested.size());
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test void explicitEndUsesTheActualLineEndInsteadOfTheClippedPrefixEnd() throws Exception {
        String line = "a".repeat(1 << 20);
        var source = new Prefixes(List.of(line), true);
        var text = ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 80, -1, -1);
            await(cache, () -> cache.geometry(text, 0, 0, 80) != null);
            assertFalse(cache.complete(text, 0));
            cache.prepare(text, 0, 1, 0, 80, 0, Integer.MAX_VALUE);
            await(cache, () -> cache.suggestedLeft(text, 0, Integer.MAX_VALUE) >= 0);
            assertEquals(1, source.fullReads.get());
            assertTrue(cache.endKnown(text, 0));
            assertEquals(line.length(), cache.sourceLength(text, 0));
            assertTrue(cache.line(text, 0).length() < 32_768);
            assertEquals(line.length() - 80 + 1, cache.suggestedLeft(text, 0, Integer.MAX_VALUE));
        }
    }

    @Test void movingRightAtTheViewportBoundaryWaitsForTheWholeFollowingGrapheme() throws Exception {
        String cluster = "e" + "\u0301".repeat(10_000);
        var source = new Prefixes(List.of("a".repeat(40) + cluster + "z".repeat(1 << 20)), false);
        var text = ready(source);
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 40, -1, -1);
            await(cache, () -> cache.geometry(text, 0, 0, 40) != null);
            var geometry = cache.geometry(text, 0, 0, 40);
            assertTrue(geometry.preparedOffset(39));
            assertFalse(geometry.preparedOffset(40), "following clipped grapheme must stay on the worker");

            cache.prepare(text, 0, 1, 0, 40, 0, 40);
            await(cache, () -> cache.suggestedLeft(text, 0, 40) >= 0);
            int left = cache.suggestedLeft(text, 0, 40);
            geometry = cache.geometry(text, 0, left, 40);
            assertTrue(geometry.preparedOffset(40));
            assertEquals(40 + cluster.length(), geometry.nextBoundary(40));
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test void prefixCapabilitySurvivesAnImmutableSourceSliceWithoutReadingExcludedRows() throws Exception {
        var source = new Prefixes(List.of("excluded".repeat(4096), "wanted".repeat(4096), "later".repeat(4096)), false);
        var text = ready(ImmutableLineSources.slice(source, 1, 2));
        try (var cache = new PreviewReadCache()) {
            cache.prepare(text, 0, 1, 0, 40, -1, -1);
            await(cache, () -> cache.geometry(text, 0, 0, 40) != null);
            assertTrue(cache.line(text, 0).toString().startsWith("wanted"));
            assertEquals(List.of(1), source.rows);
            assertEquals(0, source.fullReads.get());
        }
    }

    @Test void regexAnchorsWaitForTheActualEndInsteadOfMatchingAnArtificialPrefixEnd() throws Exception {
        String line = "a".repeat(20_000) + "b";
        var source = new Prefixes(List.of(line), true);
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(source, 30_000, 30_000, "UTF-8", 1, 1, true));
            var bounds = new Rect(0, 0, 80, 1);
            var notification = new Rect(0, 1, 80, 1);
            long deadline = System.nanoTime() + 5_000_000_000L;
            OpeningPreviewView.Frame frame;
            while ((frame = view.prepare(bounds, notification, false)).rows().getFirst().text() == null) {
                view.collect();
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(1);
            }
            assertTrue(frame.rows().getFirst().clipped());
            assertEquals(-1, frame.rows().getFirst().visible().endColumn(), "prefix must not claim a real line break");
            assertEquals(0, source.fullReads.get());

            view.searchHighlight("^a+$", new SearchOptions(false, SearchOptions.MatchMode.REGEX), -1, 0, 0);
            frame = view.prepare(bounds, notification, false);
            assertTrue(frame.rows().getFirst().matches().isEmpty(), "clipped a-prefix must not satisfy the $ anchor");
            while (frame.rows().getFirst().text().length() != line.length()) {
                view.collect(); frame = view.prepare(bounds, notification, false);
                assertTrue(System.nanoTime() < deadline);
                Thread.sleep(1);
            }
            assertTrue(frame.rows().getFirst().matches().isEmpty());
            assertFalse(frame.rows().getFirst().clipped());
            assertEquals(1, source.fullReads.get());

            view.searchHighlight("^a+b$", new SearchOptions(false, SearchOptions.MatchMode.REGEX), -1, 0, 0);
            frame = view.prepare(bounds, notification, false);
            assertTrue(frame.rows().getFirst().matches().isEmpty());
            assertTrue(view.highlightLimited(), "full-line regex must retain the canonical viewport work budget");
            assertEquals(line.length(), frame.rows().getFirst().text().length());
            assertEquals(1, source.fullReads.get(), "optional regex refusal must not pretend the clipped prefix was complete");
        }
    }

    static AvailableText ready(dev.tuink.editor.document.ImmutableLineSource source) {
        return AvailableText.capture(null, new DocumentReadyRange(source, 2L << 30, 2L << 30,
            "UTF-8", 1, 1, true), null);
    }

    private static final class ResidentRows implements ImmutableLineSource {
        private final List<String> rows;
        private int reads;
        ResidentRows(List<String> rows) { this.rows = rows; }
        @Override public int lineCount() { return rows.size(); }
        @Override public int residentLineLength(int line) { return rows.get(line).length(); }
        @Override public ImmutableText lineText(int line) { reads++; return ImmutableText.of(rows.get(line)); }
    }

    static void await(PreviewReadCache cache, BooleanSupplier complete) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (true) {
            cache.collect();
            assertNull(cache.failure());
            if (complete.getAsBoolean()) return;
            assertTrue(System.nanoTime() < deadline, "preview worker did not publish its bounded read");
            Thread.sleep(1);
        }
    }

    static final class Prefixes implements PrefixLineSource {
        private final Thread owner = Thread.currentThread();
        private final List<String> lines;
        private final boolean fullAllowed;
        final AtomicInteger fullReads = new AtomicInteger();
        final List<Integer> requested = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> rows = Collections.synchronizedList(new ArrayList<>());
        Prefixes(List<String> lines, boolean fullAllowed) { this.lines = lines; this.fullAllowed = fullAllowed; }
        @Override public int lineCount() { return lines.size(); }
        @Override public long utf16Length() { return lines.stream().mapToLong(String::length).sum(); }
        @Override public ImmutableText lineText(int line) { throw new AssertionError("No whole-line import on the UI owner"); }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled();
            fullReads.incrementAndGet();
            assertTrue(fullAllowed, "viewport must not fall back to a full source line");
            return ImmutableText.of(lines.get(line));
        }
        @Override public LinePrefix readLinePrefix(int line, int maximum, TextReadOperation operation) throws IOException {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled();
            requested.add(maximum); rows.add(line);
            String value = lines.get(line);
            int end = Math.min(maximum, value.length());
            if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end++;
            return new LinePrefix(ImmutableText.of(value.substring(0, end)), end == value.length());
        }
    }
}
