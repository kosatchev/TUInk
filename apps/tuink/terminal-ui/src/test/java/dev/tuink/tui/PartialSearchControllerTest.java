package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.ByteIndexedLineSource;
import dev.tuink.editor.storage.DocumentReadyRange;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PartialSearchControllerTest {
    @Test void joinedBoundaryMatchesCountOnceAndReuseTheNavigationLine() throws Exception {
        int[] reads = new int[1];
        var ready = new DocumentReadyRange(new Tracking(List.of("a A"), reads), 3, 7, "UTF-8", 1, 1, false);
        var preview = AvailableTextTest.preview(List.of("a A"), List.of("A B A"), 3, 7, List.of(2L));
        var text = AvailableText.capture(preview, ready, null);
        assertArrayEquals(new int[] {0}, reads, "Capturing an overlap must not read the provider on the owner");
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "A B"); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 5), test.search.selected());
            assertTrue(test.search.status().startsWith("Найдено: 1 "), test.search.status());
            assertArrayEquals(new int[] {1}, reads);
            for (int index = 0; index < 10; index++) { test.search.navigate(index % 2 == 0); test.drain(); }
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 5), test.search.selected());
            assertArrayEquals(new int[] {2}, reads, "Only the first navigation may read the joined line again");
        }
    }

    @Test void repeatedNavigationAndWrappingReuseTheAlreadyRetainedImmutableLine() throws Exception {
        int[] reads = new int[1];
        var text = ranges(new Tracking(List.of("a🙂a🙂a"), reads), 100, 100, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "a"); test.drain();
            assertArrayEquals(new int[] {1}, reads, "The initial count reads the source once");
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 3, 4), test.search.selected());
            assertArrayEquals(new int[] {2}, reads, "The first navigation owns a separate immutable line");
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 6, 7), test.search.selected());
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 3, 4), test.search.selected());
            test.search.navigate(false); test.drain();
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected());
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 6, 7), test.search.selected(),
                "Backward wrap uses the retained line's exact UTF-16 length");
            assertArrayEquals(new int[] {2}, reads,
                "Next, Previous and wrapping must not reread a line already owned by the navigator");
            assertSame(text, test.search.selectedScope());
        }
    }

    @Test void expansionToANewImmutableRootReplacesTheCachedNavigationLine() throws Exception {
        int[] initialReads = new int[1], appendedReads = new int[1];
        var initial = ranges(new Tracking(List.of("a a"), initialReads), 3, 3, true, 1);
        var appended = ranges(new Tracking(List.of("a a a"), appendedReads), 5, 5, true, 1);
        assertTrue(initial.sameDecoding(appended));
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(initial, "a"); test.drain();
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 3), test.search.selected());
            assertArrayEquals(new int[] {2}, initialReads);
            test.update(appended, "a"); test.drain();
            assertSame(initial, test.search.selectedScope());
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 4, 5), test.search.selected(),
                "Automatic expansion preserves navigation but must use the new immutable line identity");
            assertSame(appended, test.search.selectedScope());
            assertArrayEquals(new int[] {2}, appendedReads);
            assertArrayEquals(new int[] {2}, initialReads);
        }
    }

    @Test void navigatingToAnotherLineReadsOnlyWhenTheRetainedLineChanges() throws Exception {
        int[] reads = new int[2];
        var text = ranges(new Tracking(List.of("a a", "a a"), reads), 100, 100, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "a"); test.drain();
            test.search.navigate(false); test.drain();
            assertArrayEquals(new int[] {2, 1}, reads);
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 1, 0, 1), test.search.selected());
            assertArrayEquals(new int[] {2, 2}, reads);
            test.search.navigate(false); test.drain();
            test.search.navigate(true); test.drain();
            assertArrayEquals(new int[] {2, 2}, reads);
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 3), test.search.selected());
            assertArrayEquals(new int[] {3, 2}, reads,
                "Returning to an evicted navigation line requires one fresh provider read");
        }
    }

    @Test void changingQueryOptionsOrCancellingInvalidatesTheRetainedNavigationLine() throws Exception {
        int[] reads = new int[1];
        var text = ranges(new Tracking(List.of("a A a A"), reads), 100, 100, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "a"); test.drain();
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 4, 5), test.search.selected());

            test.update(text, "A"); test.drain();
            int beforeQueryNavigation = reads[0];
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 6, 7), test.search.selected());
            assertEquals(beforeQueryNavigation + 1, reads[0]);

            var insensitive = new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING);
            test.search.update(text, "A", insensitive); test.drain();
            int beforeOptionsNavigation = reads[0];
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 3), test.search.selected());
            assertEquals(beforeOptionsNavigation + 1, reads[0]);

            test.search.cancel(); test.drain();
            assertNull(test.search.scope());
            test.search.update(text, "A", insensitive); test.drain();
            int beforeRestartedNavigation = reads[0];
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 2, 3), test.search.selected());
            assertEquals(beforeRestartedNavigation + 1, reads[0],
                "Cancellation must release the old navigator even if the same query is reopened");
        }
    }

    @Test void aNewDecoderOrGenerationReadsItsOwnLineAndExactLength() throws Exception {
        int[] reads = new int[1], decodedReads = new int[1], rotatedReads = new int[1];
        var source = new Tracking(List.of("a a"), reads);
        var initial = ranges(source, 100, 100, true, 1);
        var decoded = AvailableText.capture(null, new DocumentReadyRange(
            new Tracking(List.of("a a a"), decodedReads), 100, 100, "windows-1251", 1, 2, true), null);
        var rotated = ranges(new Tracking(List.of("a a a a"), rotatedReads), 100, 100, true, 2);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(initial, "a"); test.drain();
            test.search.navigate(false); test.drain();
            assertArrayEquals(new int[] {2}, reads);
            test.update(decoded, "a"); test.drain();
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 4, 5), test.search.selected());
            assertSame(decoded, test.search.selectedScope());
            assertArrayEquals(new int[] {2}, decodedReads);
            test.update(rotated, "a"); test.drain();
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 6, 7), test.search.selected());
            assertSame(rotated, test.search.selectedScope());
            assertArrayEquals(new int[] {2}, rotatedReads);
            assertArrayEquals(new int[] {2}, reads, "Later scopes must not reread the abandoned source");
        }
    }

    @Test void automaticExpansionDoesNotCancelFiniteNavigationInThePreviousCapturedScope() throws Exception {
        var source = new BlockingNavigationSource(List.of("a", "a", "a"));
        var initial = ranges(source, 30, 100, false, 1);
        var full = AvailableText.capture(null, AvailableTextTest.ready(List.of("a", "a", "a", "a"), 100, 100, true, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(initial, "a"); test.drain();
            source.blocking.set(true);
            test.search.navigate(false);
            Thread navigation = new Thread(test.navigation.removeFirst(), "blocked-partial-navigation");
            navigation.start();
            try {
                assertTrue(source.entered.await(5, TimeUnit.SECONDS));
                test.update(full, "a");
                Fixture.run(test.counts.removeFirst());
                test.search.tick();
                assertSame(full, test.search.scope());
                assertTrue(test.search.status().startsWith("Найдено: 4 · расшир."));
            } finally {
                source.release.countDown(); navigation.join(5000);
                assertFalse(navigation.isAlive());
            }
            test.drain();
            assertEquals(new PartialSearchController.Hit(false, 1, 0, 1), test.search.selected(),
                "Publishing larger count ranges must not starve a user-requested Next");
            assertSame(initial, test.search.selectedScope(), "The navigation result belongs to its finite captured snapshot");
        }
    }

    @Test void anExplicitRefreshStillRevokesNavigationEvenWhenAutomaticGrowthWouldPreserveIt() throws Exception {
        var source = new BlockingNavigationSource(List.of("a", "a", "a"));
        var initial = ranges(source, 30, 100, false, 1);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(initial, "a"); test.drain();
            source.blocking.set(true);
            test.search.navigate(false);
            Thread navigation = new Thread(test.navigation.removeFirst(), "revoked-partial-navigation");
            navigation.start();
            try {
                assertTrue(source.entered.await(5, TimeUnit.SECONDS));
                test.search.refresh();
                test.search.tick();
                Fixture.run(test.counts.removeFirst());
                test.search.tick();
            } finally {
                source.release.countDown(); navigation.join(5000);
                assertFalse(navigation.isAlive());
            }
            test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected(),
                "A cancelled pre-refresh Next must not replace the refreshed first selection");
        }
    }

    @Test void nextAfterExpansionMapsTheSelectedOldTailToItsNewAbsolutePrefixLine() throws Exception {
        List<String> lines = java.util.stream.IntStream.range(0, 10).mapToObj(line ->
            String.format(java.util.Locale.ROOT, "%-9s", line == 1 ? "hit head" : line == 8 ? "hit old"
                : line == 9 ? "hit new" : "row" + line)).toList();
        var preview = AvailableTextTest.preview(List.of(lines.get(0)), List.of(lines.get(8)), 10, 89, List.of(80L));
        var old = AvailableText.capture(preview, null, null);
        var full = ranges(new Indexed(lines), 99, 99, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(old, "hit"); test.drain();
            assertEquals(new PartialSearchController.Hit(true, 0, 0, 3), test.search.selected());
            test.update(full, "hit"); test.drain();
            assertSame(old, test.search.selectedScope());
            assertTrue(test.search.status().startsWith("Найдено: 3 · расшир."));
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 9, 0, 3), test.search.selected(),
                "Next must continue after absolute line 8, rather than wrap from a stale tail ordinal");
            assertSame(full, test.search.selectedScope());
        }
    }

    @Test void progressAlreadyObservedByAnOldProducerCannotBecomeTheNewRequestsResult() throws Exception {
        var channel = new PartialSearchController.ProgressChannel();
        var oldHit = new PartialSearchController.Hit(false, 100, 0, 3);
        channel.publish(1, 100, oldHit);
        var observed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            var old = channel.read(1);
            observed.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            channel.publish(old.request(), old.count() + 1, old.first());
        });
        worker.start();
        assertTrue(observed.await(5, TimeUnit.SECONDS));
        channel.publish(2, 0, null);
        release.countDown(); worker.join(5000);
        assertFalse(worker.isAlive());
        assertNull(channel.read(2), "A late old count/hit must never be adopted by the new query");
        var currentHit = new PartialSearchController.Hit(false, 0, 0, 1);
        channel.publish(2, 1, currentHit);
        assertEquals(new PartialSearchController.Progress(2, 1, currentHit), channel.read(2));
    }

    @Test void repeatedRangePublicationsDoNotPostponeTheInitialSearchForever() throws Exception {
        var first = AvailableText.capture(null, AvailableTextTest.ready(List.of("a"), 10, 100, false, 1), null);
        var next = AvailableText.capture(null, AvailableTextTest.ready(List.of("a", "a"), 20, 100, false, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING, 150)) {
            test.update(first, "a");
            assertEquals(150, test.search.nanosUntilWakeup(1));
            test.now.set(101);
            test.update(next, "a");
            assertEquals(50, test.search.nanosUntilWakeup(101));
            test.now.set(150); test.search.tick();
            assertTrue(test.counts.isEmpty());
            test.now.set(151); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 2 · частично"));
            assertSame(next, test.search.scope());
        }
    }

    @Test void fixedScopeKeepsItsPartialBadgeAfterLoadingAndRefreshCapturesTheFullDocument() throws Exception {
        var first = AvailableText.capture(null, AvailableTextTest.ready(List.of("a", "b"), 20, 100, false, 1), null);
        var full = AvailableText.capture(null, AvailableTextTest.ready(List.of("a", "b", "a", "a"), 100, 100, true, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(first, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 1 · частично"));
            test.update(full, "a"); test.drain();
            assertSame(first, test.search.scope());
            assertTrue(test.search.status().startsWith("Найдено: 1 · частично"));
            test.search.refresh(); test.drain();
            assertSame(full, test.search.scope());
            assertTrue(test.search.status().startsWith("Найдено: 3 · фикс."));
            assertFalse(test.search.status().contains("частично"));
        }
    }

    @Test void changingTheQueryAndBackspacingToOldTextBothCaptureTheCurrentRanges() throws Exception {
        var first = AvailableText.capture(null, AvailableTextTest.ready(List.of("aa", "b"), 20, 100, false, 1), null);
        var full = AvailableText.capture(null, AvailableTextTest.ready(List.of("aa", "b", "a"), 100, 100, true, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(first, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 2 · частично"));
            test.update(full, "aa"); test.drain();
            assertSame(full, test.search.scope());
            assertTrue(test.search.status().startsWith("Найдено: 1 · фикс."));
            test.update(full, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 3 · фикс."));
            assertFalse(test.search.status().contains("частично"));
        }
    }

    @Test void expansionRechecksOnlyTheBoundaryLineAndTheNewPrefix() throws Exception {
        int[] reads = new int[5];
        var first = ranges(new Tracking(List.of("a", "a", "a"), reads), 30, 100, false, 1);
        var full = ranges(new Tracking(List.of("a", "a", "a", "a", "a"), reads), 100, 100, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(first, "a"); test.drain();
            assertArrayEquals(new int[] {1, 1, 1, 0, 0}, reads);
            var selected = test.search.selected();
            test.update(full, "a"); test.drain();
            assertArrayEquals(new int[] {1, 1, 2, 1, 1}, reads,
                "A publication must reuse old counts and revisit only the last boundary line");
            assertTrue(test.search.status().startsWith("Найдено: 5 · расшир."));
            assertEquals(selected, test.search.selected(), "A larger scope must preserve the selected match");
            assertSame(first, test.search.selectedScope(), "Selection retains the immutable range set it addresses");
        }
    }

    @Test void aCodecNameChangeCannotReuseTheOldExpandingPrefixCount() throws Exception {
        int[] oldReads = new int[2], newReads = new int[2];
        var initial = ranges(new Tracking(List.of("a a", "a"), oldReads), 100, 100, true, 1);
        var decodedAgain = AvailableText.capture(null,
            new DocumentReadyRange(new Tracking(List.of("other", "x a"), newReads),
                100, 100, "windows-1251", 1, 1, true), null);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(initial, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 3 · расшир."));
            test.update(decodedAgain, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 1 · расшир."));
            assertArrayEquals(new int[] {1, 1}, newReads, "A new codec must rescan every prefix line");
            assertSame(decodedAgain, test.search.selectedScope());
            assertEquals(new PartialSearchController.Hit(false, 1, 2, 3), test.search.selected());
            assertNull(PartialSearchController.projectHit(initial, new PartialSearchController.Hit(false, 0, 0, 1),
                decodedAgain, dev.tuink.editor.storage.StorageOperation.untracked()));
        }
    }

    @Test void expandingASuccessfulQueryKeepsTheKnownPrefixCountWhileItsDeltaIsPending() throws Exception {
        var first = AvailableText.capture(null, AvailableTextTest.ready(List.of("aa", "aa", "aa"), 30, 100, false, 1), null);
        var full = AvailableText.capture(null, AvailableTextTest.ready(List.of("aa", "aa", "aa", "aa"), 100, 100, true, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            test.update(first, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 6 · частично"));
            test.update(full, "a");
            assertFalse(test.search.status().startsWith("Найдено: 0"), "Retained valid prefix counts must not flicker to zero");
            assertTrue(test.search.status().contains("+"));
            test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 8 · расшир."));
        }
    }

    @Test void anExpandedZeroResultClearsThePreviousEndAnchoredSelection() throws Exception {
        var first = AvailableText.capture(null, AvailableTextTest.ready(List.of("foo"), 3, 3, true, 1), null);
        var appended = AvailableText.capture(null, AvailableTextTest.ready(List.of("foobar"), 6, 6, true, 1), null);
        try (var test = new Fixture(PartialSearchController.Policy.EXPANDING)) {
            var regex = new SearchOptions(false, SearchOptions.MatchMode.REGEX);
            test.search.update(first, "foo$", regex); test.drain();
            assertNotNull(test.search.selected());
            test.search.update(appended, "foo$", regex); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 0 · расшир."));
            assertNull(test.search.selected());
            assertNull(test.search.selectedScope());
        }
    }

    @Test void overlapIsNotCountedTwiceAndNavigationUsesTheCapturedRanges() throws Exception {
        var preview = AvailableTextTest.preview(List.of("a"), List.of("a", "a", "a"), 10, 50,
            List.of(20L, 30L, 40L));
        var ready = AvailableTextTest.ready(List.of("a", "a", "a"), 30, 50, false, 1);
        var text = AvailableText.capture(preview, ready, null);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "a"); test.drain();
            assertTrue(test.search.status().startsWith("Найдено: 5 · частично"));
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected());
            test.search.navigate(false); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 1, 0, 1), test.search.selected());
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected());
            test.search.navigate(true); test.drain();
            assertEquals(new PartialSearchController.Hit(true, 2, 0, 1), test.search.selected());
        }
    }

    @Test void aNewerQueuedQueryRevokesTheOldScanBeforeProviderReads() throws Exception {
        int[] reads = new int[2];
        var text = ranges(new Tracking(List.of("needle", "tail"), reads), 100, 100, true, 1);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(text, "needle");
            test.update(text, "absent");
            test.drain();
            assertArrayEquals(new int[] {1, 1}, reads);
            assertNull(test.search.selected());
            assertTrue(test.search.status().startsWith("Найдено: 0 · фикс."));
        }
    }

    @Test void aNewGenerationCancelsOldResultsEvenWhenTheQueryTextStaysTheSame() throws Exception {
        int[] oldReads = new int[1], newReads = new int[1];
        var old = ranges(new Tracking(List.of("needle"), oldReads), 100, 100, true, 1);
        var rotated = ranges(new Tracking(List.of("other"), newReads), 100, 100, true, 2);
        try (var test = new Fixture(PartialSearchController.Policy.FIXED)) {
            test.update(old, "needle");
            test.update(rotated, "needle");
            test.drain();
            assertEquals(0, oldReads[0]);
            assertEquals(1, newReads[0]);
            assertSame(rotated, test.search.scope());
            assertNull(test.search.selected());
            assertTrue(test.search.status().startsWith("Найдено: 0 · фикс."));
            test.search.cancel();
            assertNull(test.search.scope());
            assertEquals("", test.search.status());
        }
    }

    private static AvailableText ranges(ImmutableLineSource source, long bytes, long observed,
                                        boolean complete, long generation) {
        return AvailableText.capture(null, new DocumentReadyRange(source, bytes, observed,
            "UTF-8", generation, 1, complete), null);
    }

    private static final class Tracking implements ImmutableLineSource {
        private final Thread owner = Thread.currentThread();
        private final List<String> lines;
        private final int[] reads;
        private Tracking(List<String> lines, int[] reads) { this.lines = lines; this.reads = reads; }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) {
            assertNotSame(owner, Thread.currentThread(), "Partial search must not read a prefix on the UI owner");
            reads[line]++;
            return ImmutableText.of(lines.get(line));
        }
    }

    private static final class Indexed implements ByteIndexedLineSource {
        private final Thread owner = Thread.currentThread();
        private final List<String> lines;
        private Indexed(List<String> lines) { this.lines = lines; }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) {
            assertNotSame(owner, Thread.currentThread());
            return ImmutableText.of(lines.get(line));
        }
        @Override public TextPosition positionAtByteOffset(long raw, TextReadOperation operation) throws java.io.IOException {
            assertNotSame(owner, Thread.currentThread(), "Byte anchors belong to the detached navigation worker");
            operation.checkCancelled();
            if (raw < 0 || raw > 10L * lines.size() - 1) return null;
            int line = Math.min(lines.size() - 1, (int) (raw / 10));
            return new TextPosition(line, (int) (raw - 10L * line));
        }
        @Override public long lineStartByteOffset(int line, TextReadOperation operation) throws java.io.IOException {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled();
            java.util.Objects.checkIndex(line, lines.size());
            return 10L * line;
        }
    }

    private static final class BlockingNavigationSource implements ImmutableLineSource {
        private final List<String> lines;
        private final AtomicBoolean blocking = new AtomicBoolean();
        private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        private BlockingNavigationSource(List<String> lines) { this.lines = lines; }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) { return ImmutableText.of(lines.get(line)); }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws java.io.IOException {
            operation.checkCancelled();
            if (blocking.get() && line == 0) {
                entered.countDown();
                boolean interrupted = false;
                try {
                    while (release.getCount() != 0) {
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("Navigation fixture was not released");
                        } catch (InterruptedException ignored) { interrupted = true; }
                    }
                } finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
            operation.checkCancelled();
            return lineText(line);
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ArrayDeque<Runnable> counts = new ArrayDeque<>(), navigation = new ArrayDeque<>();
        private final AtomicLong now = new AtomicLong(1);
        private final PartialSearchController search;
        private Fixture(PartialSearchController.Policy policy) {
            this(policy, 0);
        }
        private Fixture(PartialSearchController.Policy policy, long delay) {
            search = new PartialSearchController(new DocumentIoController(counts::add),
                new DocumentIoController(navigation::add), now::get, delay);
            if (search.policy() != policy) search.togglePolicy();
        }
        private void update(AvailableText text, String query) { search.update(text, query, SearchOptions.DEFAULT); }
        private void drain() throws Exception {
            for (int attempt = 0; attempt < 30; attempt++) {
                search.tick();
                if (!counts.isEmpty()) run(counts.removeFirst());
                if (!navigation.isEmpty()) run(navigation.removeFirst());
                search.tick();
                if (counts.isEmpty() && navigation.isEmpty() && !search.busy()) return;
            }
            fail("Partial search did not finish its deterministic worker cohort: " + search.status());
        }
        private static void run(Runnable job) throws Exception {
            Thread worker = new Thread(job, "test-partial-search");
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());
        }
        @Override public void close() { search.close(); }
    }
}
