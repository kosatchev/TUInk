package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryWrite;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitReadControllerTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location(
        "file:///repo/", "file:///repo/.git/", "file:///repo/.git/");

    private static final class Host implements GitReadController.Host {
        boolean current = true, visible = true;
        final List<String> errors = new ArrayList<>();
        public boolean current(RepositorySnapshot.Location location) { return current; }
        public boolean dialogVisible(GitDialogs.State owner) { return visible; }
        public void invalidate() {}
        public void warning(String message) { errors.add(message); }
    }

    private record Plan(AtomicInteger closed) implements RepositoryWrite.Request {
        public RepositorySnapshot.Location location() { return LOCATION; }
        public RepositorySnapshot.Head head() { return null; }
        public String label() { return "Prepared operation"; }
        public String target() { return "file"; }
        public void close() { closed.incrementAndGet(); }
    }

    @Test void replacementRevokesTheOldProviderAndDisposesItsReadyPlanExactlyOnce() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        var closed = new AtomicInteger();
        var cancelled = new AtomicReference<BooleanSupplier>();
        var accepted = new ArrayList<String>();
        try (var reads = new GitReadController(new UiSessionState(), new Host(), new DocumentIoController(tasks::add))) {
            reads.read(LOCATION, null, stop -> {
                cancelled.set(stop);
                return new Plan(closed);
            }, ignored -> fail("Replaced plan must not publish"));
            tasks.remove().run();
            reads.read(LOCATION, null, stop -> "replacement", accepted::add);
            assertTrue(cancelled.get().getAsBoolean());
            assertEquals(0, closed.get(), "Cleanup must be scheduled on the worker");
            while (!tasks.isEmpty()) tasks.remove().run();
            reads.collect();
            assertEquals(List.of("replacement"), accepted);
            assertEquals(1, closed.get());
        }
        assertEquals(1, closed.get());
    }

    @Test void aChangedRepositoryDisposesThePlanWithoutPublishingOrBlockingItsOwner() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        var host = new Host();
        var closed = new AtomicInteger();
        try (var reads = new GitReadController(new UiSessionState(), host, new DocumentIoController(tasks::add))) {
            reads.read(LOCATION, null, stop -> new Plan(closed), ignored -> fail("Repository changed"));
            tasks.remove().run();
            host.current = false;
            reads.collect();
            assertFalse(reads.busy());
            assertEquals(0, closed.get());
            tasks.remove().run();
            assertEquals(1, closed.get());
            assertTrue(host.errors.isEmpty());
        }
    }

    @Test void failureUsesTheCapturedFormAndNeverAnUnrelatedCurrentDialog() {
        var ui = new UiSessionState(); var host = new Host();
        var owner = new GitDialogs.State(GitDialogs.Mode.MERGE, LOCATION);
        var replacement = new GitDialogs.State(GitDialogs.Mode.STASH, LOCATION);
        ui.gitDialog = owner; owner.loading = true;
        try (var reads = new GitReadController(ui, host, new DocumentIoController(Runnable::run))) {
            reads.read(LOCATION, owner, stop -> { throw new IOException("Original operation failed"); }, ignored -> fail());
            ui.gitDialog = replacement;
            reads.collect();
            assertEquals("", replacement.error);
            assertEquals("", owner.error);
            assertEquals(List.of("Original operation failed"), host.errors);
            ui.gitDialog = owner;
            reads.read(LOCATION, owner, stop -> { throw new IOException("Visible operation failed"); }, ignored -> fail());
            reads.collect();
            assertEquals("Visible operation failed", owner.error);
            assertFalse(owner.loading);
            assertEquals(1, host.errors.size());
        }
    }

    @Test void hiddenOwnerAndBackgroundPollingHaveDifferentErrorDelivery() {
        var ui = new UiSessionState(); var host = new Host();
        var owner = new GitDialogs.State(GitDialogs.Mode.STASH, LOCATION);
        ui.gitDialog = owner; host.visible = false;
        try (var reads = new GitReadController(ui, host, new DocumentIoController(Runnable::run))) {
            reads.read(LOCATION, owner, stop -> { throw new IOException("Hidden form failed"); }, ignored -> fail());
            reads.collect();
            reads.read(LOCATION, owner, stop -> { throw new IOException("Polling failed"); }, ignored -> fail(), true);
            reads.collect();
            assertEquals("", owner.error);
            assertEquals(List.of("Hidden form failed"), host.errors);
        }
    }

    @Test void successfulPublicationTransfersOwnershipAndShutdownReleasesOnlyUnpublishedPlans() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        var acceptedClosed = new AtomicInteger(); var abandonedClosed = new AtomicInteger();
        var accepted = new ArrayList<Plan>();
        var reads = new GitReadController(new UiSessionState(), new Host(), new DocumentIoController(tasks::add));
        reads.read(LOCATION, null, stop -> new Plan(acceptedClosed), accepted::add);
        tasks.remove().run(); reads.collect();
        reads.read(LOCATION, null, stop -> new Plan(abandonedClosed), ignored -> fail());
        tasks.remove().run(); reads.close();
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(0, acceptedClosed.get());
        assertEquals(1, abandonedClosed.get());
        accepted.getFirst().close();
        assertEquals(1, acceptedClosed.get());
    }
}
