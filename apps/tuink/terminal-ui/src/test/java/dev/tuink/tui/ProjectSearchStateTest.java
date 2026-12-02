package dev.tuink.tui;

import dev.tuink.workbench.jvm.search.ProjectSearchController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.search.ProjectSearch;
import dev.tuink.project.search.SearchPreferences;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectSearchStateTest {
    @TempDir Path root;

    @Test void detachedStateDebouncesAndCapturesInputsWithoutAnyPresentationControls() throws Exception {
        Path scope = Files.createDirectory(root.resolve("selected"));
        Files.writeString(scope.resolve("note.md"), "needle needle");
        Files.writeString(scope.resolve("other.txt"), "needle");
        Files.writeString(root.resolve("outside.md"), "needle");
        var project = new ProjectContext(); project.open(root);
        var port = new StatePort(input("needle", "*.md", scope));
        var captures = new AtomicInteger();
        long debounce = TimeUnit.MILLISECONDS.toNanos(200);
        try (var controller = new ProjectSearchController(project, port, () -> {})) {
            var initial = port.latest;
            controller.changed(0);
            assertTrue(port.latest.pending());
            assertTrue(port.latest.dirty());
            assertFalse(initial.pending(), "An earlier observation is an immutable snapshot");
            controller.tick(() -> { captures.incrementAndGet(); return List.of(); }, Map.of(), Map.of(), debounce - 1);
            assertEquals(0, captures.get());
            assertEquals(1, controller.nanosUntilWakeup(debounce - 1));
            controller.tick(() -> { captures.incrementAndGet(); return List.of(); }, Map.of(), Map.of(), debounce);
            assertEquals(1, captures.get());

            // A worker must use the accepted input, even if controls already hold another draft.
            port.input = input("absent", "*.txt", root);
            await(controller, port, debounce);
            var terminal = port.latest;
            assertEquals(ProjectSearch.Outcome.COMPLETE, terminal.finished().outcome());
            assertEquals(2, terminal.finished().matches());
            assertEquals(List.of("selected/note.md"), terminal.batches().stream()
                .flatMap(batch -> batch.matches().stream()).map(match -> match.target().label()).distinct().toList());
            assertNotNull(port.labelThread.get());
            assertNotSame(Thread.currentThread(), port.labelThread.get(), "Only the captured label function runs on the worker");
            assertTrue(port.inputs > 0);
            assertTrue(port.adoptions > 0);
            assertThrows(UnsupportedOperationException.class, () -> terminal.batches().clear());

            controller.reset();
            assertTrue(port.latest.batches().isEmpty());
            assertNull(port.latest.finished());
            assertEquals(2, terminal.finished().matches(), "Reset cannot mutate an earlier observation");
            assertEquals(2, terminal.batches().stream().mapToInt(batch -> batch.matches().size()).sum());
        }
    }

    private static ProjectSearchController.Input input(String query, String includes, Path scope) {
        return new ProjectSearchController.Input(query, new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, false),
            SearchPreferences.defaults(), includes, "", false, true, DocumentOpenMode.UTF_8, scope);
    }

    private static void await(ProjectSearchController controller, StatePort port, long now) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (port.latest.finished() == null && System.nanoTime() < deadline) {
            controller.tick(List::of, Map.of(), Map.of(), now);
            Thread.sleep(1);
        }
        assertNotNull(port.latest.finished(), "Detached search did not finish");
        assertNull(port.latest.error());
    }

    private static final class StatePort implements ProjectSearchController.Port {
        final Thread owner = Thread.currentThread();
        final AtomicReference<Thread> labelThread = new AtomicReference<>();
        ProjectSearchController.Input input;
        ProjectSearchController.Observation latest;
        int inputs, adoptions;
        StatePort(ProjectSearchController.Input input) { this.input = input; }
        @Override public ProjectSearchController.Input input() {
            assertSame(owner, Thread.currentThread()); inputs++; return input;
        }
        @Override public void adopt(ProjectSearchController.Observation observation) {
            assertSame(owner, Thread.currentThread()); adoptions++; latest = observation;
        }
        @Override public Function<Path, String> labels(Path root) {
            assertSame(owner, Thread.currentThread());
            var threads = labelThread;
            return path -> { threads.set(Thread.currentThread()); return root.relativize(path).toString().replace('\\', '/'); };
        }
    }
}
