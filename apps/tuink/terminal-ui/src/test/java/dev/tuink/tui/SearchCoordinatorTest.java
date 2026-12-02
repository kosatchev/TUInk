package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import dev.tuink.workbench.notes.NotesSearchController;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.workbench.concurrent.SearchCoordinator;
import dev.tuink.workbench.concurrent.SearchWorker;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import dev.tuink.project.search.SearchPreferences;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchCoordinatorTest {
    @TempDir Path directory;
    record Event(Integer progress, boolean finished) {}

    @Test void cancelledBlockingReadKeepsTheSharedWorkerUntilItActuallyReturns() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var accepted = new ArrayList<Event>();
        try (var worker = new SearchWorker();
             var first = coordinator(worker, accepted);
             var second = coordinator(worker, accepted)) {
            first.start((cancelled, events) -> {
                entered.countDown();
                try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                events.accept(new Event(null, true));
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                first.revoke();
                second.schedule(0, true, true, true);
                assertFalse(second.ready(1), "Revocation cannot start a second blocking reader");
                assertTrue(accepted.isEmpty());
            } finally { release.countDown(); }
            await(() -> { first.collect(); return second.ready(1); });
            assertTrue(accepted.isEmpty(), "The cancelled reader cannot publish its completion");
            second.start((cancelled, events) -> events.accept(new Event(null, true)));
            await(() -> { second.collect(); return accepted.size() == 1; });
            assertTrue(accepted.getFirst().finished());
        }
    }

    @Test void supersededQueuedBatchesCannotEnterTheNextGeneration() throws Exception {
        var accepted = new ArrayList<Event>(); var emitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var coordinator = coordinator(null, accepted)) {
            coordinator.start((cancelled, events) -> {
                events.accept(new Event(null, false)); emitted.countDown();
                try { release.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            });
            try {
                assertTrue(emitted.await(3, TimeUnit.SECONDS));
                long previous = coordinator.generation();
                coordinator.revoke(); coordinator.schedule(0, true, true, true);
                assertNotEquals(previous, coordinator.generation());
            } finally { release.countDown(); }
            await(() -> { coordinator.collect(); return coordinator.ready(1); });
            assertTrue(accepted.isEmpty());
            coordinator.start((cancelled, events) -> events.accept(new Event(null, true)));
            await(() -> { coordinator.collect(); return accepted.size() == 1; });
            assertTrue(accepted.getFirst().finished());
        }
    }

    @Test void unexpectedWorkerFailureIsReportedByTheOwnerWithoutAConsoleStackTrace() throws Exception {
        var failures = new AtomicInteger();
        try (var coordinator = new SearchCoordinator<Event, Integer>(null, () -> {}, Event::progress, Event::finished,
            event -> {}, progress -> {}, failures::incrementAndGet)) {
            coordinator.start((cancelled, events) -> { throw new AssertionError("synthetic worker failure"); });
            await(() -> { coordinator.collect(); return failures.get() == 1; });
            assertFalse(coordinator.running());
            assertEquals(1, failures.get());
        }
    }

    @Test void automaticOffAndUserStopHaveTheSamePolicyAcrossModeSwitches() throws Exception {
        var reads = new AtomicInteger();
        var source = new NotesSearch.Source() {
            public String id() { return "note"; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                reads.incrementAndGet();
                return new NotesSearch.Input(NoteDocument.parse("a needle word", "note.md"), "v1");
            }
        };
        try (var search = new NotesSearchController(() -> {})) {
            search.preferences(false, 1);
            search.inventory("vault", 1, List.of(source), 0);
            search.changed("needle", SearchOptions.DEFAULT, 0);
            search.collect(TimeUnit.SECONDS.toNanos(1));
            assertFalse(search.state().pending()); assertEquals(0, reads.get());
            search.active(false, 0); search.active(true, 0);
            search.collect(TimeUnit.SECONDS.toNanos(1)); assertEquals(0, reads.get());
            search.request(0);
            await(() -> { search.collect(0); return search.state().finished() != null; });
            assertEquals(1, search.state().hits().size()); assertEquals(1, reads.get());
            search.preferences(true, 1); search.stop();
            search.active(false, 0); search.active(true, 0);
            search.collect(TimeUnit.SECONDS.toNanos(1));
            assertEquals(1, reads.get(), "A manual Stop cannot resume merely because the mode changed");
            assertEquals(NotesSearch.Outcome.CANCELLED, search.state().finished().outcome());
        }
    }

    @Test void leavingAnExecutingModeStopsItAndReturningDebouncesOnlyItsInterruptedRun() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var source = new NotesSearch.Source() {
            public String id() { return "note"; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                if (reads.incrementAndGet() == 1) {
                    entered.countDown();
                    try { assertTrue(release.await(3, TimeUnit.SECONDS)); }
                    catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                }
                return new NotesSearch.Input(NoteDocument.parse("needle", "note.md"), "v1");
            }
        };
        try (var search = new NotesSearchController(() -> {})) {
            search.inventory("vault", 1, List.of(source), 0);
            search.changed("needle", false, 0); search.request(0); search.collect(0);
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                search.active(false, 0);
                assertFalse(search.state().running()); assertFalse(search.state().pending());
                assertEquals(NotesSearch.Outcome.CANCELLED, search.state().finished().outcome());
                search.active(true, 0);
                assertTrue(search.state().pending());
                search.collect(TimeUnit.MILLISECONDS.toNanos(199)); assertEquals(1, reads.get());
            } finally { release.countDown(); }
            await(() -> {
                search.collect(TimeUnit.MILLISECONDS.toNanos(200));
                return search.state().finished() != null && search.state().finished().outcome() == NotesSearch.Outcome.COMPLETE;
            });
            assertEquals(2, reads.get()); assertEquals(1, search.state().hits().size());
        }
    }

    @Test void completedFileResultsSurviveModeSwitchWithoutCapturingOrReadingAgain() throws Exception {
        Files.writeString(directory.resolve("note.txt"), "needle");
        var project = new ProjectContext(); project.open(directory);
        var panel = new ProjectSearchPanel(); panel.query.set("needle");
        var captures = new AtomicInteger();
        try (var search = new ProjectSearchController(project, new ProjectSearchStateAdapter(panel), () -> {})) {
            search.request();
            await(() -> {
                search.tick(() -> { captures.incrementAndGet(); return List.of(); }, Map.of(), Map.of(), System.nanoTime());
                return panel.finished != null;
            });
            var finished = panel.finished; long ticket = search.generation();
            search.active(false, System.nanoTime()); search.active(true, System.nanoTime());
            search.tick(() -> { captures.incrementAndGet(); return List.of(); }, Map.of(), Map.of(), System.nanoTime());
            assertSame(finished, panel.finished); assertEquals(1, captures.get());
            assertEquals(1, panel.matches()); assertNotEquals(ticket, search.generation());
            assertEquals(search.generation(), panel.resultGeneration);
        }
    }

    @Test void disablingAutomaticCancelsThePendingFileRunBeforeItCanReadSources() {
        var project = new ProjectContext(); project.open(directory);
        var panel = new ProjectSearchPanel(); panel.query.set("needle");
        var captures = new AtomicInteger();
        try (var search = new ProjectSearchController(project, new ProjectSearchStateAdapter(panel), () -> {})) {
            search.changed(0); assertTrue(panel.pending);
            var previous = panel.preferences;
            panel.preferences = new SearchPreferences(false, previous.respectIgnore(), previous.hidden(), previous.exclusions(),
                previous.encoding(), previous.maximumFileMiB(), previous.maximumMatches());
            search.preferencesChanged(0); assertFalse(panel.pending);
            search.tick(() -> { captures.incrementAndGet(); return List.of(); }, Map.of(), Map.of(), TimeUnit.SECONDS.toNanos(1));
            assertEquals(0, captures.get()); assertFalse(panel.running);
        }
    }

    private static SearchCoordinator<Event, Integer> coordinator(SearchWorker worker, List<Event> accepted) {
        return new SearchCoordinator<>(worker, () -> {}, Event::progress, Event::finished,
            accepted::add, progress -> {}, () -> fail("Search ended unexpectedly"));
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do { if (condition.getAsBoolean()) return; Thread.sleep(1); } while (System.nanoTime() < deadline);
        fail("Search did not reach the expected state");
    }
}
