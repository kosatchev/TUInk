package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.TextReadPendingException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class PagedTextControllerTest {
    @Test
    void onlyACompletedDerivedReadRequestsImmediateOwnerWork() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var reads = controller(jobs, () -> () -> true, failure -> fail(failure))) {
            assertFalse(reads.hasImmediateWork());
            assertTrue(reads.prepare(new TextReadPendingException(operation -> operation.checkCancelled())));
            assertFalse(reads.hasImmediateWork());
            runWorker(jobs);
            assertTrue(reads.hasImmediateWork());
            assertTrue(reads.hasImmediateWork(), "Readiness must leave the receipt for owner collection");
            assertFalse(reads.readyToReplay());
            reads.collect();
            assertFalse(reads.hasImmediateWork());
        }
    }

    @Test
    void openingAControlDialogDoesNotRestartAnUnchangedBlockedDocumentView() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger inputFocus = new AtomicInteger();
        AtomicInteger layout = new AtomicInteger();
        var missing = new TextReadPendingException(operation -> operation.checkCancelled());
        try (var reads = new PagedTextController(fence(inputFocus), fence(layout), failure -> {}, () -> {},
            () -> new DocumentIoController(jobs::add))) {
            for (int attempt = 0; attempt < 64; attempt++) {
                assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
            }
            assertFalse(reads.prepare(missing));
            inputFocus.incrementAndGet();
            assertTrue(reads.preparationBlocked(), "quit/modal focus must not restart the same expensive render");
            layout.incrementAndGet();
            assertFalse(reads.preparationBlocked());
            assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
        }
    }

    @Test
    void mutuallyEvictingRenderPagesStopAfterABoundedCohortAndReportOnce() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger physicalReads = new AtomicInteger();
        List<IOException> failures = new ArrayList<>();
        var missing = new TextReadPendingException(operation -> physicalReads.incrementAndGet());
        try (var reads = controller(jobs, () -> () -> true, failures::add)) {
            for (int attempt = 0; attempt < 64; attempt++) {
                assertTrue(reads.prepare(missing));
                assertTrue(reads.prepare(missing), "frames during the same read must not spend retry attempts");
                assertEquals(1, jobs.size());
                runWorker(jobs); reads.collect();
            }
            assertFalse(reads.prepare(missing));
            assertTrue(reads.preparationBlocked());
            for (int repeated = 0; repeated < 10; repeated++) assertFalse(reads.prepare(missing));
            assertEquals(64, physicalReads.get());
            assertTrue(jobs.isEmpty());
            assertEquals(1, failures.size(), "a blocked render must not spin or repeat the notice each frame");
            assertFalse(reads.busy());
            assertTrue(reads.acceptsInput(), "navigation must remain available to recover the view");
        }
    }

    @Test
    void sourceLayoutChangesAndSuccessfulFramesResetOnlyTheDerivedCohort() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger cohort = new AtomicInteger();
        var missing = new TextReadPendingException(operation -> operation.checkCancelled());
        try (var reads = controller(jobs, fence(cohort), failure -> {})) {
            for (int attempt = 0; attempt < 64; attempt++) {
                assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
            }
            assertFalse(reads.prepare(missing));
            cohort.incrementAndGet();
            assertFalse(reads.preparationBlocked(), "a new view/layout fence must revoke the old error frame");
            assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
            reads.preparationSucceeded();
            for (int attempt = 0; attempt < 64; attempt++) {
                assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
            }
            assertFalse(reads.prepare(missing));
            reads.resetPreparation();
            assertFalse(reads.preparationBlocked());
            assertTrue(reads.prepare(missing)); runWorker(jobs); reads.collect();
        }
    }

    @Test
    void renderMissesAndCommandEndpointRetriesHaveIndependentBudgets() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger endpointReads = new AtomicInteger();
        AtomicBoolean accepted = new AtomicBoolean();
        List<IOException> failures = new ArrayList<>();
        var renderMissing = new TextReadPendingException(operation -> operation.checkCancelled());
        try (var reads = controller(jobs, () -> () -> true, failures::add)) {
            for (int attempt = 0; attempt < 63; attempt++) {
                assertTrue(reads.prepare(renderMissing)); runWorker(jobs); reads.collect();
            }
            reads.executeInput(() -> {
                if (endpointReads.get() < 2) throw new TextReadPendingException(operation -> endpointReads.incrementAndGet());
                accepted.set(true);
            }, 128);
            runWorker(jobs); reads.collect();
            runWorker(jobs); reads.collect();
            assertTrue(accepted.get());
            assertTrue(failures.isEmpty());
            assertTrue(reads.prepare(renderMissing)); runWorker(jobs); reads.collect();
            assertFalse(reads.prepare(renderMissing));
            assertEquals(1, failures.size());
        }
    }

    @Test
    void detachedCommandRetainsItsReceiptAcrossAnEndpointMissAndKeepsFollowingInputOrdered() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger scans = new AtomicInteger();
        AtomicBoolean endpointResident = new AtomicBoolean();
        List<String> accepted = new ArrayList<>();
        try (var reads = controller(jobs, () -> () -> true, failure -> fail(failure))) {
            reads.executeInput(() -> reads.perform(operation -> {
                scans.incrementAndGet(); return "result";
            }, result -> {
                if (!endpointResident.get()) throw new TextReadPendingException(operation -> endpointResident.set(true));
                accepted.add(result);
            }), 128);
            reads.executeInput(() -> accepted.add("following"), 128);
            runWorker(jobs);
            reads.collect();
            assertEquals(List.of(), accepted);
            runWorker(jobs);
            reads.collect();
            reads.collect();
            assertEquals(List.of("result", "following"), accepted);
            assertEquals(1, scans.get(), "Acceptance retries must never repeat detached search/edit work");
        }
    }

    @Test
    void aMissReadsOffOwnerThenReplaysEveryInputInOrderIncludingTabSwitches() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicBoolean resident = new AtomicBoolean();
        AtomicInteger revision = new AtomicInteger();
        AtomicReference<String> tab = new AtomicReference<>("first");
        List<String> accepted = new ArrayList<>();
        Thread owner = Thread.currentThread();
        TextReadPendingException missing = new TextReadPendingException(operation -> {
            assertNotSame(owner, Thread.currentThread());
            operation.checkCancelled(); resident.set(true);
        });
        try (var reads = controller(jobs, fence(revision), failure -> fail(failure))) {
            assertFalse(reads.readyToReplay());
            assertFalse(reads.hasImmediateWork());
            reads.executeInput(() -> {
                if (!resident.get()) throw missing;
                accepted.add(tab.get() + ":a"); revision.incrementAndGet();
            }, 128);
            reads.executeInput(() -> accepted.add(tab.get() + ":b"), 128);
            reads.executeInput(() -> tab.set("second"), 128);
            reads.executeInput(() -> accepted.add(tab.get() + ":c"), 128);
            assertTrue(reads.busy());
            assertFalse(reads.readyToReplay(), "A pending physical read must retain the bounded retry wait");
            assertFalse(reads.hasImmediateWork());
            assertEquals(List.of(), accepted);

            runWorker(jobs);
            assertFalse(reads.readyToReplay(), "The owner must collect the receipt before replaying input");
            assertTrue(reads.hasImmediateWork(), "A completed page must be collected without another physical-read delay");
            reads.collect();
            assertEquals(List.of("first:a"), accepted, "One input is replayed per owner turn");
            assertTrue(reads.readyToReplay(), "Resident queued input must run on the next turn without an I/O retry delay");
            assertTrue(reads.hasImmediateWork());
            reads.collect(); reads.collect(); reads.collect();

            assertEquals(List.of("first:a", "first:b", "second:c"), accepted);
            assertFalse(reads.busy());
            assertFalse(reads.readyToReplay(), "A drained queue must not keep the event loop awake");
            assertFalse(reads.hasImmediateWork());
        }
    }

    @Test
    void replacedOrRetiredDocumentRevokesLateReadAndItsInputCohort() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger revision = new AtomicInteger();
        AtomicInteger edits = new AtomicInteger();
        try (var reads = controller(jobs, fence(revision), failure -> fail(failure))) {
            reads.executeInput(() -> { throw new TextReadPendingException(operation -> operation.checkCancelled()); }, 128);
            reads.executeInput(edits::incrementAndGet, 128);
            revision.incrementAndGet();

            reads.collect();
            runWorker(jobs);
            reads.collect();

            assertEquals(0, edits.get());
            assertFalse(reads.busy());
        }
    }

    @Test
    void queueWatermarkAppliesBackpressureWithoutDroppingAlreadyDecodedInput() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicBoolean resident = new AtomicBoolean();
        AtomicInteger accepted = new AtomicInteger();
        try (var reads = controller(jobs, () -> () -> true, failure -> fail(failure))) {
            reads.executeInput(() -> {
                if (!resident.get()) throw new TextReadPendingException(operation -> resident.set(true));
                accepted.incrementAndGet();
            }, 128);
            int enqueued = 1;
            while (reads.acceptsInput()) {
                reads.executeInput(accepted::incrementAndGet, 512 * 1024);
                enqueued++;
            }
            assertEquals(3, enqueued);
            runWorker(jobs);
            while (reads.busy()) reads.collect();

            assertEquals(enqueued, accepted.get());
            assertTrue(reads.acceptsInput());
        }
    }

    @Test
    void anAlreadyPublishedActionIsNeverRepeatedAfterItsDerivedReadMisses() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger revision = new AtomicInteger();
        try (var reads = controller(jobs, fence(revision), failure -> fail(failure))) {
            reads.executeInput(() -> {
                revision.incrementAndGet();
                throw new TextReadPendingException(operation -> operation.checkCancelled());
            }, 128);
            runWorker(jobs);
            reads.collect();
            assertEquals(1, revision.get());
            assertFalse(reads.busy());
        }
    }

    @Test
    void aFailedReadReportsOnceAndDoesNotWriteQueuedInputIntoAnotherDocument() throws Exception {
        Queue<Runnable> jobs = new ArrayDeque<>();
        AtomicInteger edits = new AtomicInteger();
        List<IOException> failures = new ArrayList<>();
        try (var reads = controller(jobs, () -> () -> true, failures::add)) {
            reads.executeInput(() -> { throw new TextReadPendingException(operation -> {
                throw new IOException("page unavailable");
            }); }, 128);
            reads.executeInput(edits::incrementAndGet, 128);
            runWorker(jobs);
            reads.collect(); reads.collect();
            assertEquals(0, edits.get());
            assertEquals(1, failures.size());
            assertEquals("page unavailable", failures.get(0).getMessage());
            assertFalse(reads.busy());
        }
    }

    private static PagedTextController controller(Queue<Runnable> jobs, Supplier<BooleanSupplier> fence,
        java.util.function.Consumer<IOException> failure) {
        return new PagedTextController(fence, failure, () -> {}, () -> new DocumentIoController(jobs::add));
    }

    private static Supplier<BooleanSupplier> fence(AtomicInteger revision) {
        return () -> { int captured = revision.get(); return () -> revision.get() == captured; };
    }

    private static void runWorker(Queue<Runnable> jobs) throws Exception {
        Thread worker = new Thread(jobs.remove());
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive(), "Prepared text read did not finish");
    }
}
