package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitSelectionActionsTest {
    @Test void anOldInvocationCannotBeRetargetedToTheNewSelection() {
        var warnings = new ArrayList<String>();
        var first = new AtomicInteger();
        var second = new AtomicInteger();
        try (var actions = new GitSelectionActions(new Service(), () -> {}, warnings::add,
                new DocumentIoController(Runnable::run))) {
            actions.opened(GitSelectionActions.Selection.action("Branch: first", "Compare", LOCATION, () -> true,
                first::incrementAndGet, null));
            var old = actions.menu().invocation(TuinkCommand.GIT_SELECTION_OPEN);
            actions.opened(GitSelectionActions.Selection.action("Branch: second", "Compare", LOCATION, () -> true,
                second::incrementAndGet, null));
            actions.execute(TuinkCommand.GIT_SELECTION_OPEN, old, () -> true);
            assertEquals(0, first.get());
            assertEquals(0, second.get());
            assertEquals(List.of(GitSelectionActions.STALE), warnings);
            actions.execute(TuinkCommand.GIT_SELECTION_OPEN,
                actions.menu().invocation(TuinkCommand.GIT_SELECTION_OPEN), () -> true);
            assertEquals(1, second.get());
        }
    }

    @Test void changingTheSelectedObjectRevokesTheCapturedCommandWithoutReplacingItsCaption() {
        var selected = new AtomicBoolean(true);
        var opened = new AtomicInteger();
        var warnings = new ArrayList<String>();
        try (var actions = new GitSelectionActions(new Service(), () -> {}, warnings::add,
                new DocumentIoController(Runnable::run))) {
            actions.opened(GitSelectionActions.Selection.action("Commit: original", "Open changes", LOCATION,
                selected::get, opened::incrementAndGet, null));
            var command = actions.menu().invocation(TuinkCommand.GIT_SELECTION_OPEN);
            actions.tick(true, true, () -> { throw new AssertionError("Menu navigation must retain its original selection"); });
            assertTrue(actions.menu().openEnabled());
            selected.set(false);
            actions.tick(true, true, () -> null);
            assertEquals("Commit: original", actions.menu().target());
            assertFalse(actions.menu().openEnabled());
            actions.execute(TuinkCommand.GIT_SELECTION_OPEN, command, () -> true);
            assertEquals(0, opened.get());
            assertEquals(List.of(GitSelectionActions.STALE), warnings);
        }
    }

    @Test void aLatePreparationDoesNotPublishIntoAnotherMenu() {
        var executor = new Queue();
        var service = new Service();
        var opened = new AtomicInteger();
        try (var actions = new GitSelectionActions(service, () -> {}, ignored -> {},
                new DocumentIoController(executor))) {
            actions.opened(GitSelectionActions.Selection.file(REQUEST, () -> true, ignored -> opened.incrementAndGet()));
            actions.tick(true, true, () -> null);
            assertFalse(actions.menu().openEnabled());
            actions.opened(GitSelectionActions.Selection.action("Branch: replacement", "Compare", LOCATION,
                () -> true, opened::incrementAndGet, null));
            executor.runNext();
            actions.tick(true, true, () -> null);
            assertEquals("Branch: replacement", actions.menu().target());
            assertTrue(actions.menu().openEnabled());
            assertEquals(0, service.comparisons);
            assertEquals(0, opened.get());
        }
    }

    @Test void aCompletedValidationCannotOpenDiffAfterANewerInputIntent() {
        var executor = new Queue();
        var currentIntent = new AtomicBoolean(true);
        var opened = new AtomicInteger();
        var warnings = new ArrayList<String>();
        try (var actions = new GitSelectionActions(new Service(), () -> {}, warnings::add,
                new DocumentIoController(executor))) {
            actions.opened(GitSelectionActions.Selection.file(REQUEST, () -> true, ignored -> opened.incrementAndGet()));
            actions.tick(true, true, () -> null);
            executor.runNext();
            actions.tick(true, true, () -> null);
            assertTrue(actions.menu().openEnabled());
            actions.execute(TuinkCommand.GIT_SELECTION_OPEN,
                actions.menu().invocation(TuinkCommand.GIT_SELECTION_OPEN), currentIntent::get);
            executor.runNext();
            currentIntent.set(false);
            actions.tick(false, false, () -> null);
            assertEquals(0, opened.get());
            assertTrue(warnings.isEmpty());
        }
    }

    @Test void aVisibleDiffRetainsItsVersionInsteadOfReadingANewerOne() {
        var service = new Service();
        var opened = new ArrayList<RepositoryComparison.Snapshot>();
        try (var actions = new GitSelectionActions(service, () -> {}, ignored -> {},
                new DocumentIoController(Runnable::run))) {
            actions.opened(GitSelectionActions.Selection.file(SNAPSHOT, () -> true, opened::add));
            actions.tick(true, true, () -> null);
            assertTrue(actions.menu().openEnabled());
            assertEquals(0, service.comparisons);
            actions.execute(TuinkCommand.GIT_SELECTION_OPEN,
                actions.menu().invocation(TuinkCommand.GIT_SELECTION_OPEN), () -> true);
            actions.tick(false, false, () -> null);
            assertEquals(List.of(SNAPSHOT), opened);
            assertEquals(0, service.comparisons);
        }
    }

    @Test void stageTransfersOnlyThePreparedSavedVersionAndRevokesTheConsumedMenuToken() {
        var warnings = new ArrayList<String>();
        try (var actions = new GitSelectionActions(new Service(), () -> {}, warnings::add,
                new DocumentIoController(Runnable::run))) {
            actions.opened(GitSelectionActions.Selection.file(SNAPSHOT, () -> true, ignored -> {}));
            assertTrue(actions.menu().stageEnabled());
            var invocation = actions.menu().invocation(TuinkCommand.GIT_STAGE_SAVED);
            var request = actions.stage(invocation);
            assertEquals(REQUEST, request.comparison()); assertEquals(SNAPSHOT.version(), request.version());
            assertNull(actions.stage(invocation));
            assertEquals(List.of(GitSelectionActions.STALE), warnings);
        }
    }

    private static final RepositorySnapshot.Location LOCATION =
        new RepositorySnapshot.Location("file:///repository", "file:///repository/.git", "file:///repository/.git");
    private static final RepositorySnapshot.Head HEAD =
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0);
    private static final RepositorySnapshot.Entry ENTRY = new RepositorySnapshot.Entry(
        new GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)), null,
        RepositorySnapshot.Change.NONE, RepositorySnapshot.Change.MODIFIED, false, RepositorySnapshot.Submodule.NONE);
    private static final RepositoryComparison.Request REQUEST =
        new RepositoryComparison.Request(LOCATION, HEAD, ENTRY, RepositoryComparison.Kind.UNSTAGED);
    private static final RepositoryComparison.Snapshot SNAPSHOT = new RepositoryComparison.Snapshot(
        REQUEST, new RepositoryComparison.Version(HEAD.objectId(), "index", "digest", 1),
        List.of(), List.of(), null, false, "");

    private static final class Service implements RepositoryService {
        int comparisons;
        @Override public Result status(String folder, BooleanSupplier cancelled) {
            return new Ready(new RepositorySnapshot(LOCATION, HEAD, List.of(ENTRY), false));
        }
        @Override public RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
            comparisons++;
            return new RepositoryComparison.Ready(SNAPSHOT);
        }
        @Override public boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) { return true; }
    }
    private static final class Queue implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) { tasks.addLast(task); }
        void runNext() { tasks.removeFirst().run(); }
    }
}
