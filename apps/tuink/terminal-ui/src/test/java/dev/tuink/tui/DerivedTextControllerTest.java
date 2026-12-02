package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.PreparedTextRead;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DerivedTextControllerTest {
    @Test void derivedWorkRunsOffOwnerAndItsCompletionOnlyWakesTheOwner() throws Exception {
        Thread owner = Thread.currentThread();
        var jobs = new ArrayDeque<Runnable>();
        var prepared = new AtomicBoolean();
        var signals = new AtomicInteger();
        PreparedTextRead work = operation -> {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled(); prepared.set(true);
        };
        try (var controller = new DerivedTextController(failure -> fail(failure), signals::incrementAndGet,
                () -> new DocumentIoController(jobs::add))) {
            controller.update(work, () -> true);
            assertTrue(controller.busy());
            assertFalse(prepared.get());
            runWorker(jobs);
            assertTrue(prepared.get());
            assertTrue(controller.busy(), "The worker cannot collect its own owner receipt");
            assertTrue(controller.collect());
            assertFalse(controller.busy());
            assertTrue(signals.get() > 0);
        }
    }

    @Test void aNewRevisionAbandonsQueuedDerivedWorkWithoutRunningIt() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        var oldReads = new AtomicInteger();
        var newReads = new AtomicInteger();
        try (var controller = new DerivedTextController(failure -> fail(failure), () -> {},
                () -> new DocumentIoController(jobs::add))) {
            controller.update(operation -> oldReads.incrementAndGet(), () -> true);
            controller.update(operation -> newReads.incrementAndGet(), () -> true);
            runWorker(jobs); runWorker(jobs);
            controller.collect();
            assertEquals(0, oldReads.get());
            assertEquals(1, newReads.get());
            assertFalse(controller.busy());
        }
    }

    private static void runWorker(ArrayDeque<Runnable> jobs) throws Exception {
        var worker = new Thread(jobs.removeFirst());
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
    }
}
