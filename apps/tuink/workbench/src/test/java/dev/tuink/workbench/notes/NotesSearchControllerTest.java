package dev.tuink.workbench.notes;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class NotesSearchControllerTest {
    private static final long DEBOUNCE = TimeUnit.MILLISECONDS.toNanos(200);

    @Test void aCompletedEmptySearchIsStaleWhenAPreviouslyExcludedNoteEntersTheGroup() throws Exception {
        var vault = new Object();
        var added = new Source("new", "needle");
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(vault, 1, List.of(), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            assertEquals(NotesSearch.Outcome.COMPLETE, controller.state().finished().outcome());
            assertEquals(0, controller.state().finished().matches());
            long old = controller.generation();

            controller.inventory(vault, 2, List.of(added), 0);
            assertTrue(controller.state().stale());
            assertTrue(controller.state().pending());
            assertNull(controller.state().finished(), "Old COMPLETE cannot describe the new inventory");
            assertNotEquals(old, controller.generation());
            controller.collect(DEBOUNCE - 1);
            assertEquals(0, added.reads.get());
            await(controller, DEBOUNCE, () -> controller.state().finished() != null);
            assertEquals(List.of("new"), controller.state().hits().stream().map(NotesSearch.Hit::id).toList());
            assertEquals(1, added.reads.get());
        }
    }

    @Test void capturesAtTheSameSelectedMembershipRevisionDoNotRestartACompletedSearch() throws Exception {
        var vault = new Object();
        var first = new Source("same", "needle");
        var equivalentCapture = new Source("same", "needle");
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(vault, 1, List.of(first), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            long generation = controller.generation();
            var terminal = controller.state().finished();
            controller.inventory(vault, 1, List.of(equivalentCapture), DEBOUNCE);
            controller.collect(DEBOUNCE);
            assertEquals(generation, controller.generation());
            assertSame(terminal, controller.state().finished());
            assertEquals(1, first.reads.get());
            assertEquals(0, equivalentCapture.reads.get());
        }
    }

    @Test void metadataInspectionCanRestoreAcceptedCompleteCoverageWithoutReadingTheUnchangedInventory() throws Exception {
        var vault = new Object();
        var source = new Source("selected", "needle");
        var recaptured = new Source("selected", "needle");
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(vault, 1, List.of(source), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            var accepted = controller.state();

            controller.freezeCoverage();
            long frozen = controller.generation();
            assertNotEquals(accepted.generation(), frozen);
            assertTrue(controller.state().stale());
            assertNull(controller.state().finished());
            assertEquals(accepted.hits(), controller.state().hits());
            assertNotEquals(frozen, controller.state().resultGeneration(), "A paused frame cannot authorize navigation");
            controller.freezeCoverage();
            assertEquals(frozen, controller.generation(), "Repeated pending metadata observations share one fence");
            controller.collect(DEBOUNCE * 10);
            assertEquals(1, source.reads.get());
            assertFalse(controller.state().pending());

            controller.inventory(vault, 1, List.of(recaptured), 0);
            controller.resumeCoverage(0);
            controller.collect(DEBOUNCE * 10);
            assertSame(accepted.finished(), controller.state().finished());
            assertEquals(accepted.hits(), controller.state().hits());
            assertFalse(controller.state().stale());
            assertEquals(controller.generation(), controller.state().resultGeneration());
            assertEquals(1, source.reads.get()); assertEquals(0, recaptured.reads.get());
            controller.resumeCoverage(0);
            assertEquals(frozen, controller.generation());
        }
    }

    @Test void aConfirmedMembershipChangeCannotRestoreTheFinishedSavedBeforeMetadataInspection() throws Exception {
        var vault = new Object();
        var added = new Source("new", "needle");
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(vault, 1, List.of(), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            var obsolete = controller.state().finished();
            controller.freezeCoverage();
            controller.inventory(vault, 2, List.of(added), 0);
            controller.collect(DEBOUNCE * 10);
            assertTrue(controller.state().stale()); assertNull(controller.state().finished());
            assertEquals(0, added.reads.get(), "A search cannot start against an unresolved metadata inventory");
            controller.resumeCoverage(0);
            controller.collect(DEBOUNCE - 1);
            assertNull(controller.state().finished()); assertEquals(0, added.reads.get());
            await(controller, DEBOUNCE, () -> controller.state().finished() != null);
            assertNotSame(obsolete, controller.state().finished());
            assertEquals(1, added.reads.get());
            assertEquals(List.of("new"), controller.state().hits().stream().map(NotesSearch.Hit::id).toList());
        }
    }

    @Test void aFrozenRunningSearchRejectsItsQueuedFinishedAndRestartsOnlyAfterMetadataResolves() throws Exception {
        var gate = new CompletionGate();
        var source = new Source("note", "needle");
        try (var controller = new NotesSearchController(gate)) {
            try {
                controller.inventory(new Object(), 1, List.of(source), 0);
                controller.changed("needle", false, 0); controller.request(0); controller.collect(0);
                gate.awaitQueued();
                controller.freezeCoverage();
                assertTrue(controller.state().stale()); assertNull(controller.state().finished());
                gate.releaseAndAwaitFinished();
                controller.collect(DEBOUNCE * 10);
                assertTrue(controller.state().hits().isEmpty()); assertNull(controller.state().finished());
                assertFalse(controller.state().running()); assertFalse(controller.state().pending());
                assertEquals(1, source.reads.get());

                controller.resumeCoverage(0);
                controller.collect(DEBOUNCE - 1);
                assertEquals(1, source.reads.get());
                await(controller, DEBOUNCE, () -> controller.state().finished() != null);
                assertEquals(2, source.reads.get(), "Interrupted coverage needs one replacement run to finish");
                assertEquals(1, controller.state().hits().size());
                assertEquals(NotesSearch.Outcome.COMPLETE, controller.state().finished().outcome());
            } finally { gate.release(); }
        }
    }

    @Test void changedQueriesAndParticipatingVersionsDiscardSavedCoverageWhileMetadataIsPaused() throws Exception {
        for (boolean changeQuery : List.of(true, false)) {
            var vault = new Object();
            var old = new Source("note", "needle");
            var updated = new Source("note", changeQuery ? "fresh" : "needle needle");
            try (var controller = new NotesSearchController(() -> {})) {
                controller.inventory(vault, 1, List.of(old), 0);
                controller.changed("needle", false, 0); controller.request(0);
                await(controller, 0, () -> controller.state().finished() != null);
                var previous = controller.state().finished();
                controller.freezeCoverage();
                controller.inventory(vault, 1, List.of(updated), 0);
                controller.changed(changeQuery ? "fresh" : "needle", false, 0);
                controller.collect(DEBOUNCE * 10);
                assertNull(controller.state().finished());
                assertEquals(0, updated.reads.get());
                controller.resumeCoverage(0);
                await(controller, DEBOUNCE, () -> controller.state().finished() != null);
                assertNotSame(previous, controller.state().finished());
                assertEquals(changeQuery ? "fresh" : "needle", controller.state().query());
                assertEquals(changeQuery ? 1 : 2, controller.state().finished().matches());
                assertEquals(1, updated.reads.get()); assertEquals(1, old.reads.get());
            }
        }
    }

    @Test void unchangedMetadataRestoresStoppedCoverageWithoutAuthorizingHitsFromThePreviousQuery() throws Exception {
        var source = new Source("note", "needle");
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(new Object(), 1, List.of(source), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            controller.changed("fresh", false, 0); controller.stop();
            var stopped = controller.state();
            assertTrue(stopped.stale());
            assertNotEquals(stopped.generation(), stopped.resultGeneration());
            controller.freezeCoverage(); controller.resumeCoverage(0);
            controller.collect(DEBOUNCE * 10);
            assertSame(stopped.finished(), controller.state().finished());
            assertEquals(NotesSearch.Outcome.CANCELLED, controller.state().finished().outcome());
            assertEquals(stopped.hits(), controller.state().hits());
            assertTrue(controller.state().stale());
            assertNotEquals(controller.state().generation(), controller.state().resultGeneration());
            assertFalse(controller.state().pending()); assertEquals(1, source.reads.get());
        }
    }

    @Test void stopReplacementAndCloseDiscardPausedCoveragePermanently() throws Exception {
        for (int action = 0; action < 3; action++) {
            var source = new Source("old", "needle");
            try (var controller = new NotesSearchController(() -> {})) {
                controller.inventory(new Object(), 1, List.of(source), 0);
                controller.changed("needle", false, 0); controller.request(0);
                await(controller, 0, () -> controller.state().finished() != null);
                var old = controller.state().finished();
                controller.freezeCoverage();
                if (action == 0) controller.stop();
                else if (action == 1) controller.inventory(new Object(), 1, List.of(), 0);
                else controller.close();
                controller.resumeCoverage(0);
                if (action == 1) await(controller, DEBOUNCE, () -> controller.state().finished() != null);
                else controller.collect(DEBOUNCE);
                assertNotSame(old, controller.state().finished());
                assertEquals(1, source.reads.get());
                if (action == 0) assertEquals(NotesSearch.Outcome.CANCELLED, controller.state().finished().outcome());
                if (action == 1) { assertTrue(controller.state().hits().isEmpty()); assertEquals(0, controller.state().finished().notes()); }
                if (action == 2) assertNull(controller.state().finished());
            }
        }
    }

    @Test void queuedMatchesProgressAndCompletionCannotEnterAReplacementVault() throws Exception {
        var gate = new CompletionGate();
        var replacement = new Source("new-vault", "needle");
        try (var controller = new NotesSearchController(gate)) {
            try {
                controller.inventory(new Object(), 1, List.of(new Source("old-vault", "needle")), 0);
                controller.changed("needle", false, 0); controller.request(0); controller.collect(0);
                gate.awaitQueued();
                assertTrue(controller.state().hits().isEmpty());
                assertEquals(0, controller.state().progress().notes());

                controller.inventory(new Object(), 1, List.of(replacement), 0);
                controller.collect(0);
                assertTrue(controller.state().hits().isEmpty());
                assertNull(controller.state().finished());
                assertEquals(0, controller.state().progress().notes());
                gate.releaseAndAwaitFinished();
                await(controller, DEBOUNCE, () -> controller.state().finished() != null);
                assertEquals(List.of("new-vault"), controller.state().hits().stream().map(NotesSearch.Hit::id).toList());
                assertEquals(1, controller.state().finished().notes());
            } finally { gate.release(); }
        }
    }

    @Test void aRunningSearchRetainsOnlyTheLatestPendingInventory() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var old = new Source("old", "needle") {
            @Override public NotesSearch.Input read(NotesSearch.Control control) {
                entered.countDown(); waitFor(release);
                return super.read(control);
            }
        };
        var middle = new Source("middle", "needle");
        var latest = new Source("latest", "needle");
        var vault = new Object();
        try (var controller = new NotesSearchController(() -> {})) {
            try {
                controller.inventory(vault, 1, List.of(old), 0);
                controller.changed("needle", false, 0); controller.request(0); controller.collect(0);
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                controller.inventory(vault, 2, List.of(middle), 0);
                controller.inventory(vault, 3, List.of(latest), 0);
                controller.collect(DEBOUNCE);
                assertEquals(0, middle.reads.get());
                assertEquals(0, latest.reads.get());
                release.countDown();
                await(controller, DEBOUNCE, () -> controller.state().finished() != null);
                assertEquals(0, middle.reads.get());
                assertEquals(1, latest.reads.get());
                assertEquals(List.of("latest"), controller.state().hits().stream().map(NotesSearch.Hit::id).toList());
            } finally { release.countDown(); }
        }
    }

    @Test void stoppingAPendingQueryCannotAuthorizeHitsFromThePreviousQuery() throws Exception {
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(new Object(), 1, List.of(new Source("note", "needle")), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            controller.changed("fresh", false, 0);
            controller.stop();
            assertEquals(NotesSearch.Outcome.CANCELLED, controller.state().finished().outcome());
            assertEquals(1, controller.state().hits().size());
            assertTrue(controller.state().stale());
            assertNotEquals(controller.state().generation(), controller.state().resultGeneration());
            assertFalse(controller.state().pending());
        }
    }

    @Test void stoppingAnUnchangedQueryPreservesItsAcceptedHitAuthorization() throws Exception {
        try (var controller = new NotesSearchController(() -> {})) {
            controller.inventory(new Object(), 1, List.of(new Source("note", "needle")), 0);
            controller.changed("needle", false, 0); controller.request(0);
            await(controller, 0, () -> controller.state().finished() != null);
            controller.stop();
            assertEquals(controller.state().generation(), controller.state().resultGeneration());
            assertFalse(controller.state().stale());
            assertEquals(controller.state().hits().size(), controller.state().finished().matches());
            assertThrows(UnsupportedOperationException.class, () -> controller.state().hits().clear());
        }
    }

    @Test void closingRevokesQueuedResultsAndDoesNotStartAnotherRead() throws Exception {
        var gate = new CompletionGate();
        var source = new Source("note", "needle");
        var controller = new NotesSearchController(gate);
        try {
            controller.inventory(new Object(), 1, List.of(source), 0);
            controller.changed("needle", false, 0); controller.request(0); controller.collect(0);
            gate.awaitQueued();
            controller.close();
            gate.releaseAndAwaitFinished();
            controller.collect(DEBOUNCE);
            assertTrue(controller.state().hits().isEmpty());
            assertNull(controller.state().finished());
            assertFalse(controller.state().pending());
            assertFalse(controller.state().running());
            assertEquals(1, source.reads.get());
            assertEquals(-1, controller.nanosUntilWakeup(0));
        } finally { gate.release(); controller.close(); }
    }

    private static class Source implements NotesSearch.Source {
        final String id, raw;
        final AtomicInteger reads = new AtomicInteger();
        Source(String id, String raw) { this.id = id; this.raw = raw; }
        public String id() { return id; }
        public NotesSearch.Input read(NotesSearch.Control control) {
            control.checkpoint(); reads.incrementAndGet();
            return new NotesSearch.Input(NoteDocument.parse(raw, "plain.md"), "version");
        }
    }
    private static void await(NotesSearchController controller, long now, BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            controller.collect(now);
            if (ready.getAsBoolean()) return;
            Thread.sleep(1);
        } while (System.nanoTime() < deadline);
        assertTrue(ready.getAsBoolean(), "Controlled notes search did not finish");
    }
    private static void waitFor(CountDownLatch release) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean interrupted = false;
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new AssertionError("Worker was not released");
                try { if (release.await(remaining, TimeUnit.NANOSECONDS)) return; }
                catch (InterruptedException cancelled) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static final class CompletionGate implements Runnable {
        final AtomicInteger signals = new AtomicInteger();
        final CountDownLatch queued = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        public void run() {
            int signal = signals.incrementAndGet();
            if (signal == 2) { queued.countDown(); waitFor(release); }
            if (signal == 3) finished.countDown();
        }
        void awaitQueued() throws InterruptedException { assertTrue(queued.await(5, TimeUnit.SECONDS)); }
        void releaseAndAwaitFinished() throws InterruptedException {
            release(); assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
        void release() { release.countDown(); }
    }
}
