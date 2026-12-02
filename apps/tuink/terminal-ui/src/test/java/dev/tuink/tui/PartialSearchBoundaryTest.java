package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentReadyRange;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class PartialSearchBoundaryTest {
    @Test
    @Timeout(15)
    void decoderChangeRevokesABlockedOldCountAndItsAlreadyPublishedFirstHit() throws Exception {
        countCannotCrossDecodingChange(false);
    }

    @Test
    @Timeout(15)
    void aCodecNameChangeAloneRevokesABlockedOldCountAndItsFirstHit() throws Exception {
        countCannotCrossDecodingChange(true);
    }

    private static void countCannotCrossDecodingChange(boolean codecNameOnly) throws Exception {
        var oldSource = new BlockingRead(List.of("aaaa", "aa"), 1, true);
        var oldScope = ranges(oldSource, 1);
        var currentScope = ranges(ImmutableLineSources.fromStrings(List.of("other", "x a")),
            codecNameOnly ? 1 : 2, "windows-1251");
        assertEquals(oldScope.generation, currentScope.generation);
        try (var test = new Fixture()) {
            test.search.update(oldScope, "a", SearchOptions.DEFAULT);
            Thread oldWorker = start(test.counts.removeFirst(), "blocked-old-decoder-count");
            try {
                assertTrue(oldSource.entered.await(5, TimeUnit.SECONDS));
                test.search.collect();
                assertTrue(test.search.status().startsWith("Найдено: 4+"));
                assertSame(oldScope, test.search.selectedScope());
                assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected());

                test.search.update(currentScope, "a", SearchOptions.DEFAULT);
                assertSame(currentScope, test.search.scope());
                assertNull(test.search.selected(), "A decoder change must revoke the old first-hit progress");
                assertNull(test.search.selectedScope());
                test.finishCount(5000);
                assertCurrentDecoderResult(test.search, currentScope);
            } finally {
                oldSource.release.countDown();
                join(oldWorker, 5000);
            }
            test.search.tick();
            assertCurrentDecoderResult(test.search, currentScope);
            assertFalse(test.search.busy());
        }
    }

    @Test
    @Timeout(15)
    void decoderChangeRevokesBlockedNavigationWithoutAdmittingItsLateOldPosition() throws Exception {
        navigationCannotCrossDecodingChange(false);
    }

    @Test
    @Timeout(15)
    void aCodecNameChangeAloneRevokesBlockedNavigationWithoutMovingToItsOldPosition() throws Exception {
        navigationCannotCrossDecodingChange(true);
    }

    private static void navigationCannotCrossDecodingChange(boolean codecNameOnly) throws Exception {
        var oldSource = new BlockingRead(List.of("a a", "a"), 0, false);
        var oldScope = ranges(oldSource, 1);
        var currentScope = ranges(ImmutableLineSources.fromStrings(List.of("other", "x a")),
            codecNameOnly ? 1 : 2, "windows-1251");
        assertEquals(oldScope.generation, currentScope.generation);
        try (var test = new Fixture()) {
            test.search.update(oldScope, "a", SearchOptions.DEFAULT);
            test.finishCount(5000);
            assertEquals("Найдено: 3 · фикс.", test.search.status());
            oldSource.armed.set(true);
            test.search.navigate(false);
            Thread oldWorker = start(test.navigation.removeFirst(), "blocked-old-decoder-navigation");
            try {
                assertTrue(oldSource.entered.await(5, TimeUnit.SECONDS));
                test.search.update(currentScope, "a", SearchOptions.DEFAULT);
                test.finishCount(5000);
                assertCurrentDecoderResult(test.search, currentScope);
            } finally {
                oldSource.release.countDown();
                join(oldWorker, 5000);
            }
            test.search.tick();
            assertCurrentDecoderResult(test.search, currentScope);
            assertFalse(test.search.busy());
        }
    }

    @Test
    @Timeout(60)
    void aRealDenseWorkerAggregateAboveIntegerMaxReachesTheStatusWithoutSourceSizedStorage() throws Exception {
        int width = 65_536;
        int lines = 32_769;
        long expected = (long) width * lines;
        assertTrue(expected > Integer.MAX_VALUE);
        Thread owner = Thread.currentThread();
        ImmutableText repeated = ImmutableText.of("a".repeat(width));
        var reads = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return lines; }
            @Override public long utf16Length() { return expected; }
            @Override public ImmutableText lineText(int line) {
                assertNotSame(owner, Thread.currentThread(), "The dense count must execute on its worker");
                java.util.Objects.checkIndex(line, lines);
                reads.incrementAndGet();
                return repeated;
            }
        };
        var scope = ranges(source, 1);
        try (var test = new Fixture()) {
            test.search.update(scope, "a", new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING));
            assertEquals(0, reads.get(), "Capturing the scope must not scan on the UI owner");
            assertTrue(test.search.status().contains("+"));
            test.finishCount(55_000);
            assertEquals("Найдено: " + expected + " · фикс.", test.search.status());
            assertEquals(lines, reads.get(), "Each logical line must be counted once");
            assertSame(scope, test.search.scope());
            assertSame(scope, test.search.selectedScope());
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 1), test.search.selected());
            assertFalse(test.search.busy());
        }
    }

    private static void assertCurrentDecoderResult(PartialSearchController search, AvailableText currentScope) {
        assertSame(currentScope, search.scope());
        assertSame(currentScope, search.selectedScope());
        assertEquals(currentScope.decoderRevision, search.scope().decoderRevision);
        assertEquals("Найдено: 1 · фикс.", search.status());
        assertEquals(new PartialSearchController.Hit(false, 1, 2, 3), search.selected());
    }

    private static AvailableText ranges(ImmutableLineSource source, long decoder) {
        return ranges(source, decoder, decoder == 1 ? "UTF-8" : "windows-1251");
    }

    private static AvailableText ranges(ImmutableLineSource source, long decoder, String encoding) {
        long bytes = Math.max(100, source.utf16Length() + source.lineCount());
        return AvailableText.capture(null,
            new DocumentReadyRange(source, bytes, bytes, encoding, 7, decoder, true), null);
    }

    private static Thread start(Runnable job, String name) {
        var worker = new Thread(job, name);
        worker.setDaemon(true);
        worker.start();
        return worker;
    }

    private static void join(Thread worker, long timeoutMillis) throws InterruptedException {
        worker.join(timeoutMillis);
        if (worker.isAlive()) worker.interrupt();
        assertFalse(worker.isAlive(), "Search worker exceeded its bounded test deadline");
    }

    private static final class Fixture implements AutoCloseable {
        private final ArrayDeque<Runnable> counts = new ArrayDeque<>(), navigation = new ArrayDeque<>();
        private final PartialSearchController search = new PartialSearchController(
            new DocumentIoController(counts::add), new DocumentIoController(navigation::add), () -> 1L, 0);
        private Fixture() {
            if (search.policy() != PartialSearchController.Policy.FIXED) search.togglePolicy();
        }
        private void finishCount(long timeoutMillis) throws Exception {
            search.tick();
            assertFalse(counts.isEmpty());
            join(start(counts.removeFirst(), "current-decoder-count"), timeoutMillis);
            search.tick();
            assertTrue(counts.isEmpty());
        }
        @Override public void close() { search.close(); }
    }

    /** Deliberately returns old text after cancellation, like an uninterruptible provider call. */
    private static final class BlockingRead implements ImmutableLineSource {
        private final Thread owner = Thread.currentThread();
        private final List<String> lines;
        private final int blockedLine;
        private final AtomicBoolean armed;
        private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        private BlockingRead(List<String> lines, int blockedLine, boolean armed) {
            this.lines = lines;
            this.blockedLine = blockedLine;
            this.armed = new AtomicBoolean(armed);
        }
        @Override public int lineCount() { return lines.size(); }
        @Override public ImmutableText lineText(int line) {
            assertNotSame(owner, Thread.currentThread());
            return ImmutableText.of(lines.get(line));
        }
        @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
            operation.checkCancelled();
            if (line == blockedLine && armed.get()) {
                entered.countDown();
                boolean interrupted = false;
                try {
                    while (release.getCount() != 0) {
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Blocked test provider was not released");
                        } catch (InterruptedException ignored) { interrupted = true; }
                    }
                } finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
            return lineText(line);
        }
    }
}
