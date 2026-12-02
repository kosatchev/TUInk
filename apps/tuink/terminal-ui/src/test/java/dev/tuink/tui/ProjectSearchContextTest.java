package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.search.ProjectSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectSearchContextTest {
    @TempDir Path directory;

    @Test void changingRootRejectsQueuedMatchesProgressAndCompletionBeforeSearchingTheNewFolder() throws Exception {
        Path oldRoot = Files.createDirectory(directory.resolve("old"));
        Path newRoot = Files.createDirectory(directory.resolve("new"));
        Files.writeString(oldRoot.resolve("old.txt"), "needle");
        Files.writeString(newRoot.resolve("new.txt"), "needle needle");
        var project = new ProjectContext(); project.open(oldRoot);
        var panel = panel(oldRoot);
        var gate = new CompletionGate();
        try (var controller = new ProjectSearchController(project, new ProjectSearchStateAdapter(panel), gate)) {
            try {
                startUntilQueued(controller, panel, gate);
                long previousGeneration = controller.generation();

                project.open(newRoot);
                tick(controller);
                assertCleared(panel);
                assertNotEquals(previousGeneration, controller.generation());
                assertEquals("needle", panel.query.text());
                assertEquals("*.txt", panel.includes.text());

                gate.releaseAndAwaitFinished();
                tick(controller);
                assertCleared(panel);
                search(controller, panel);
                assertEquals(2, panel.matches());
                assertEquals(List.of("new.txt"), labels(panel));
            } finally { gate.release(); }
        }
    }

    @Test void reopeningTheSameRootRevokesItsPreviousLifetimeAndItsQueuedEvents() throws Exception {
        Path root = Files.createDirectory(directory.resolve("project"));
        Path file = Files.writeString(root.resolve("note.txt"), "needle");
        var project = new ProjectContext(); project.open(root);
        var panel = panel(root);
        var gate = new CompletionGate();
        try (var controller = new ProjectSearchController(project, new ProjectSearchStateAdapter(panel), gate)) {
            try {
                startUntilQueued(controller, panel, gate);
                long previousGeneration = controller.generation();

                project.open(root);
                assertNotEquals(previousGeneration, controller.generation(),
                    "Reopening the same path still revokes the previous context before the next tick");
                assertCleared(panel);
                Files.writeString(file, "needle needle");
                gate.releaseAndAwaitFinished();
                tick(controller);
                assertCleared(panel);

                search(controller, panel);
                assertEquals(2, panel.matches(), "A fresh lifetime must read the current file");
                assertEquals(List.of("note.txt"), labels(panel));
            } finally { gate.release(); }
        }
    }

    @Test void closingTheProjectRevokesNavigationBeforeTheNextTickAndRejectsQueuedEvents() throws Exception {
        Path root = Files.createDirectory(directory.resolve("project"));
        Files.writeString(root.resolve("note.txt"), "needle");
        var project = new ProjectContext(); project.open(root);
        var panel = panel(root);
        var gate = new CompletionGate();
        try (var controller = new ProjectSearchController(project, new ProjectSearchStateAdapter(panel), gate)) {
            try {
                startUntilQueued(controller, panel, gate);
                long navigationGeneration = controller.generation();
                assertEquals(navigationGeneration, panel.resultGeneration);

                project.close();
                assertNotEquals(navigationGeneration, controller.generation(),
                    "A late search navigation must lose authorization before tick collects anything");
                assertCleared(panel);
                tick(controller);
                gate.releaseAndAwaitFinished();
                tick(controller);
                assertCleared(panel);

                controller.request();
                tick(controller);
                assertEquals("Open a folder to search", panel.error);
                assertFalse(panel.running);
                assertFalse(panel.pending);
                assertEquals(0, panel.matches());
                assertNull(panel.finished);
            } finally { gate.release(); }
        }
    }

    private static ProjectSearchPanel panel(Path scope) {
        var panel = new ProjectSearchPanel();
        panel.query.set("needle");
        panel.includes.set("*.txt");
        panel.scope = scope;
        return panel;
    }

    private static void startUntilQueued(ProjectSearchController controller, ProjectSearchPanel panel,
                                         CompletionGate gate) throws InterruptedException {
        controller.request();
        tick(controller);
        gate.awaitQueued();
        assertTrue(panel.running);
        assertEquals(0, panel.matches(), "The owner has not collected the queued match yet");
        assertEquals(0, panel.scanned, "Worker progress is queued independently of match batches");
        assertNull(panel.finished);
    }

    private static void assertCleared(ProjectSearchPanel panel) {
        assertEquals(0, panel.matches());
        assertTrue(panel.groups.isEmpty());
        assertTrue(panel.rows.isEmpty());
        assertTrue(panel.issues.isEmpty());
        assertEquals(0, panel.scanned);
        assertEquals(0, panel.skipped);
        assertEquals(-1, panel.resultGeneration);
        assertNull(panel.scope, "A directory scope belongs to the previous project lifetime");
        assertNull(panel.finished);
        assertNull(panel.error);
        assertFalse(panel.running);
        assertFalse(panel.pending);
        assertFalse(panel.stale);
    }

    private static List<String> labels(ProjectSearchPanel panel) {
        return panel.groups.values().stream().map(group -> group.target.label()).toList();
    }

    private static void search(ProjectSearchController controller, ProjectSearchPanel panel) throws InterruptedException {
        controller.request();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (panel.finished == null && System.nanoTime() < deadline) {
            tick(controller);
            Thread.sleep(1);
        }
        assertNotNull(panel.finished, "A fresh search did not finish");
        assertEquals(ProjectSearch.Outcome.COMPLETE, panel.finished.outcome());
        assertNull(panel.error);
        assertEquals(controller.generation(), panel.resultGeneration);
    }

    private static void tick(ProjectSearchController controller) {
        controller.tick(List::of, Map.of(), Map.of(), System.nanoTime());
    }

    /** One file emits Matches, Progress and Finished before its second wakeup returns. */
    private static final class CompletionGate implements Runnable {
        private final AtomicInteger signals = new AtomicInteger();
        private final CountDownLatch queued = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Override public void run() {
            int signal = signals.incrementAndGet();
            if (signal == 2) {
                queued.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS))
                        failure.set(new AssertionError("The owner did not release the queued search completion"));
                } catch (InterruptedException interrupted) {
                    failure.set(interrupted);
                    Thread.currentThread().interrupt();
                }
            }
            if (signal == 3) finished.countDown();
        }

        void awaitQueued() throws InterruptedException {
            assertTrue(queued.await(5, TimeUnit.SECONDS), "Worker did not queue its match, progress and completion");
        }

        void releaseAndAwaitFinished() throws InterruptedException {
            release();
            assertTrue(finished.await(5, TimeUnit.SECONDS), "Superseded worker did not finish");
            assertNull(failure.get(), "The controlled search worker failed");
        }

        void release() { release.countDown(); }
    }
}
