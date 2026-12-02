package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DetachedSearchNavigationTest {
    @Test void resultsArePublishedOnlyOnTheOwnerAndManualNavigationRevokesALateJump() throws Exception {
        Thread owner = Thread.currentThread();
        var jobs = new ArrayDeque<Runnable>();
        var accepted = new ArrayList<Integer>();
        AtomicBoolean current = new AtomicBoolean(true);
        try (var search = new DetachedSearchNavigation(() -> {}, () -> new DocumentIoController(jobs::add))) {
            search.perform(operation -> {
                assertNotSame(owner, Thread.currentThread());
                operation.checkCancelled();
                return 42;
            }, current::get, value -> {
                assertSame(owner, Thread.currentThread());
                accepted.add(value);
            }, error -> fail(error));
            assertTrue(search.busy());
            Thread worker = new Thread(jobs.removeFirst());
            worker.start(); worker.join(5000);
            assertFalse(worker.isAlive());
            assertTrue(accepted.isEmpty());
            current.set(false);
            search.collect();
            assertFalse(search.busy());
            assertTrue(accepted.isEmpty(), "A result must not move a view after manual navigation");
        }
    }

    @Test void replacingAQueuedRequestSkipsItsProviderAndKeepsOnlyTheCurrentResult() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        var accepted = new ArrayList<Integer>();
        AtomicInteger reads = new AtomicInteger();
        try (var search = new DetachedSearchNavigation(() -> {}, () -> new DocumentIoController(jobs::add))) {
            search.perform(operation -> { reads.incrementAndGet(); return 1; }, () -> true, accepted::add, error -> fail(error));
            search.perform(operation -> { reads.incrementAndGet(); return 2; }, () -> true, accepted::add, error -> fail(error));
            assertEquals(20_000_000L, search.nanosUntilWakeup(System.nanoTime()),
                "An unfinished Next must be collected within a short bounded input-poll interval");
            while (!jobs.isEmpty()) {
                Thread worker = new Thread(jobs.removeFirst());
                worker.start(); worker.join(5000);
                assertFalse(worker.isAlive());
            }
            assertEquals(1, reads.get());
            assertTrue(accepted.isEmpty());
            assertEquals(0, search.nanosUntilWakeup(System.nanoTime()));
            search.collect();
            assertEquals(List.of(2), accepted);
            assertEquals(-1, search.nanosUntilWakeup(System.nanoTime()));
        }
    }

    @Test void closeCancelsQueuedReadsWithoutPublishingOrWaitingForProviderWork() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        AtomicInteger reads = new AtomicInteger();
        var search = new DetachedSearchNavigation(() -> {}, () -> new DocumentIoController(jobs::add));
        search.perform(operation -> { reads.incrementAndGet(); return 1; }, () -> true,
            value -> fail("Closed search published a value"), error -> fail(error));
        search.close();
        Thread worker = new Thread(jobs.removeFirst());
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
        assertEquals(0, reads.get());
        assertFalse(search.busy());
    }

    @Test void cancellationRevokesTheNestedPreparedReadOnTheOwnerBeforeItsProviderCanStart() {
        var jobs = new ArrayDeque<Runnable>();
        var prepared = new dev.tuink.editor.session.document.PreparedDocumentOpen(
            dev.tuink.storage.jvm.JvmDocumentStorage.resource(java.nio.file.Path.of("/missing-search-result.md")),
            dev.tuink.editor.storage.DocumentOpenMode.DETECT, false);
        try (var search = new DetachedSearchNavigation(() -> {}, () -> new DocumentIoController(jobs::add))) {
            Thread owner = Thread.currentThread();
            search.perform(operation -> prepared.read(), () -> true, value -> fail("Cancelled read published"), error -> fail(error), () -> {
                assertSame(owner, Thread.currentThread()); prepared.cancel();
            });
            assertFalse(prepared.cancelled());
            search.cancel();
            assertTrue(prepared.cancelled(), "Cancelling only the outer operation would leave decoder/file I/O authorized");
            jobs.removeFirst().run(); assertFalse(search.busy());
        }
    }
}
