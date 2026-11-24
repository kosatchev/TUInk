package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryHistory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RepositoryCoordinatorTest {
    @Test void historyBootstrapNeverContinuesAnOldFoldersLateStatusReply() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var histories = new java.util.concurrent.CopyOnWriteArrayList<String>();
        RepositoryService service = new RepositoryService() {
            public Result status(String folder, java.util.function.BooleanSupplier token) {
                if (folder.equals("file:///old/")) { entered.countDown(); await(release); }
                return ready(folder);
            }
            public RepositoryHistory.PageResult history(RepositoryHistory.PageRequest request, java.util.function.BooleanSupplier token) {
                histories.add(request.target().context().location().workTree());
                return new RepositoryHistory.PageReady(new RepositoryHistory.Page(request, List.of(), false, false, "a".repeat(64)));
            }
            public RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, java.util.function.BooleanSupplier token) {
                return new RepositoryBranches.CatalogReady(new RepositoryBranches.Catalog(request, List.of(), false, 0));
            }
        };
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.context("file:///old/", 1); coordinator.openHistory(null); assertTrue(entered.await(2, TimeUnit.SECONDS));
            coordinator.context("file:///new/", 2); long latest = coordinator.openHistory(null); release.countDown(); collect(coordinator);
            assertEquals(List.of("file:///new/"), histories); assertEquals(latest, coordinator.query().id());
            var reply = assertInstanceOf(RepositoryCoordinator.HistoryReply.class, coordinator.query().reply());
            assertEquals("file:///new/", assertInstanceOf(RepositoryHistory.PageReady.class, reply.result()).page().request().target().context().location().workTree());
        } finally { release.countDown(); }
    }
    @Test void switchingFoldersRevokesEvenAnUncooperativeLateReply() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        RepositoryService service = (folder, cancelled) -> {
            if (folder.equals("file:///old/")) { entered.countDown(); await(release); }
            return ready(folder);
        };
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.context("file:///old/", 1); coordinator.tick(1, true);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            coordinator.context("file:///new/", 2); coordinator.tick(2, true);
            assertNull(coordinator.observation().result()); release.countDown();
            collect(coordinator);
            assertEquals("file:///new/", assertInstanceOf(RepositoryService.Ready.class, coordinator.observation().result()).snapshot().location().workTree());
        } finally { release.countDown(); }
    }
    @Test void refreshBurstsCoalesceAndHiddenPalettesRetainResultsWithoutPolling() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var calls = new AtomicInteger();
        RepositoryService service = (folder, cancelled) -> {
            if (calls.incrementAndGet() == 1) { entered.countDown(); await(release); }
            return ready(folder);
        };
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.context("file:///project/", 1); coordinator.tick(1, true);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int index = 0; index < 100; index++) { coordinator.refresh(); coordinator.tick(2, true); }
            assertEquals(1, calls.get()); release.countDown();
            collect(coordinator); collect(coordinator);
            assertEquals(2, calls.get());
            var result = coordinator.observation().result();
            coordinator.tick(100_000_000_000L, false);
            assertSame(result, coordinator.observation().result()); assertEquals(2, calls.get());
            assertEquals(-1, coordinator.nanosUntilWakeup(100_000_000_000L));
            coordinator.context(null, 2); coordinator.tick(100_000_000_001L, false);
            assertNull(coordinator.observation().result()); assertFalse(coordinator.observation().refreshing());
        } finally { release.countDown(); }
    }
    @Test void reopeningTheSameFolderRevokesItsPreviousGenerationAndCloseCancelsWork() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var cancelled = new CountDownLatch(1);
        var coordinator = new RepositoryCoordinator((folder, token) -> {
            entered.countDown(); await(release); if (token.getAsBoolean()) cancelled.countDown(); return ready(folder);
        }, () -> {});
        coordinator.context("file:///same/", 1); coordinator.tick(1, true);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        long previous = coordinator.observation().generation();
        coordinator.context("file:///same/", 2);
        assertTrue(coordinator.observation().generation() > previous);
        coordinator.close(); release.countDown();
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
        assertFalse(coordinator.ready());
    }
    private static RepositoryService.Ready ready(String folder) {
        return new RepositoryService.Ready(new RepositorySnapshot(new RepositorySnapshot.Location(folder, folder + ".git/", folder + ".git/"),
            new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.UNBORN, "main", "", "", 0, 0), List.of(), false));
    }
    @Test void comparisonsShareTheWorkerAndLateRepliesLoseTheirAuthority() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var active = new AtomicInteger(); var maximum = new AtomicInteger(); var calls = new AtomicInteger();
        RepositoryService service = new RepositoryService() {
            public Result status(String folder, java.util.function.BooleanSupplier cancelled) { return ready(folder); }
            public dev.tuink.project.git.RepositoryComparison.Result compare(dev.tuink.project.git.RepositoryComparison.Request request,
                java.util.function.BooleanSupplier cancelled) {
                maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                int call = calls.incrementAndGet();
                try {
                    if (call == 1) { entered.countDown(); await(release); }
                    return new dev.tuink.project.git.RepositoryComparison.Failure(Problem.COMMAND_FAILED, "reply " + call);
                } finally { active.decrementAndGet(); }
            }
        };
        var snapshot = ready("file:///repo/").snapshot();
        var entry = new RepositorySnapshot.Entry(new dev.tuink.project.git.GitPath(new byte[]{'f'}), null,
            RepositorySnapshot.Change.MODIFIED, RepositorySnapshot.Change.NONE, false, RepositorySnapshot.Submodule.NONE);
        var request = new dev.tuink.project.git.RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry,
            dev.tuink.project.git.RepositoryComparison.Kind.STAGED);
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.context("file:///repo/", 1);
            coordinator.compare(request); assertTrue(entered.await(2, TimeUnit.SECONDS));
            coordinator.context("file:///repo/", 2);
            long latest = coordinator.compare(request); assertTrue(coordinator.comparison().loading());
            release.countDown();
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> { while (calls.get() < 2 || !coordinator.ready()) Thread.sleep(5); });
            coordinator.tick(1, false);
            assertEquals(latest, coordinator.comparison().id()); assertEquals(1, maximum.get());
            assertEquals("reply 2", assertInstanceOf(dev.tuink.project.git.RepositoryComparison.Failure.class, coordinator.comparison().result()).message());
            coordinator.context(null, 3); assertNull(coordinator.comparison().result());
        } finally { release.countDown(); }
    }
    private static void collect(RepositoryCoordinator coordinator) {
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> { while (!coordinator.ready()) Thread.sleep(5); });
        coordinator.tick(10, false);
    }
    @Test void aNewForegroundQueryCancelsThePreviousKindAndCloseRevokesALateBranchReply() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var cancelled = new CountDownLatch(1);
        var changes = new AtomicInteger(); var calls = new AtomicInteger();
        RepositoryService service = new RepositoryService() {
            public Result status(String folder, java.util.function.BooleanSupplier token) { return ready(folder); }
            public RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, java.util.function.BooleanSupplier token) {
                calls.incrementAndGet(); entered.countDown(); await(release);
                if (token.getAsBoolean()) cancelled.countDown();
                return new RepositoryBranches.CatalogReady(new RepositoryBranches.Catalog(request, List.of(), false, 0));
            }
            public RepositoryBranches.ComparisonResult compareBranches(RepositoryBranches.ComparisonRequest request, java.util.function.BooleanSupplier token) {
                changes.incrementAndGet(); return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "latest comparison");
            }
        };
        var state = ready("file:///repo/").snapshot();
        var request = new RepositoryBranches.Request(state.location(), state.head());
        var ref = new RepositoryBranches.Ref("refs/heads/topic", "topic", "b".repeat(40), RepositoryBranches.Scope.LOCAL, "", "", "", RepositoryBranches.Tracking.NONE, 0, 0);
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.context("file:///repo/", 1); coordinator.branches(request);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) coordinator.branches(request);
            long latest = coordinator.compareBranches(new RepositoryBranches.ComparisonRequest(request, ref, RepositoryBranches.Mode.TIPS));
            release.countDown(); assertTrue(cancelled.await(2, TimeUnit.SECONDS)); collect(coordinator);
            assertEquals(1, calls.get()); assertEquals(1, changes.get()); assertEquals(latest, coordinator.query().id());
            var reply = assertInstanceOf(RepositoryCoordinator.ChangesReply.class, coordinator.query().reply());
            assertEquals("latest comparison", assertInstanceOf(RepositoryBranches.Failure.class, reply.result()).message());
            assertNull(coordinator.comparison().result());
        } finally { release.countDown(); }
        var lateEntered = new CountDownLatch(1); var lateRelease = new CountDownLatch(1); var closedToken = new CountDownLatch(1);
        var coordinator = new RepositoryCoordinator(new RepositoryService() {
            public Result status(String folder, java.util.function.BooleanSupplier token) { return ready(folder); }
            public RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, java.util.function.BooleanSupplier token) {
                lateEntered.countDown(); await(lateRelease); if (token.getAsBoolean()) closedToken.countDown();
                return new RepositoryBranches.CatalogReady(new RepositoryBranches.Catalog(request, List.of(), false, 0));
            }
        }, () -> {});
        try {
            coordinator.context("file:///repo/", 1); coordinator.branches(request); assertTrue(lateEntered.await(2, TimeUnit.SECONDS));
            coordinator.close(); lateRelease.countDown(); assertTrue(closedToken.await(2, TimeUnit.SECONDS));
            assertFalse(coordinator.ready()); assertNull(coordinator.query().reply());
        } finally { coordinator.close(); lateRelease.countDown(); }
    }
    @Test void manualRefreshStillDiscoversAndOwnWritesRevokeAnOlderRead() throws Exception {
        var calls = new AtomicInteger(); var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        RepositoryService service = (folder, token) -> {
            int count = calls.incrementAndGet();
            if (count == 2) { entered.countDown(); await(release); }
            return count == 2 ? new RepositoryService.Failure(RepositoryService.Problem.COMMAND_FAILED, "old status") : ready(folder);
        };
        try (var coordinator = new RepositoryCoordinator(service, () -> {})) {
            coordinator.refreshSeconds(0); coordinator.context("file:///repo/", 1); coordinator.tick(1, true); collect(coordinator);
            var visible = coordinator.observation().result(); long generation = coordinator.observation().generation();
            coordinator.tick(100_000_000_000L, true); assertEquals(1, calls.get()); assertEquals(-1, coordinator.nanosUntilWakeup(Long.MAX_VALUE));
            coordinator.refresh(); coordinator.tick(100_000_000_001L, true); assertTrue(entered.await(2, TimeUnit.SECONDS));
            coordinator.refreshAfterWrite(); assertSame(visible, coordinator.observation().result());
            assertEquals(generation, coordinator.observation().generation(), "A write does not reset the repository's navigation context");
            coordinator.tick(100_000_000_002L, true); release.countDown(); collect(coordinator);
            assertInstanceOf(RepositoryService.Ready.class, coordinator.observation().result()); assertEquals(3, calls.get());
            coordinator.refreshSeconds(10); coordinator.tick(100, true); assertEquals(0, coordinator.nanosUntilWakeup(200_000_000_000L));
        } finally { release.countDown(); }
    }
    @Test void capabilitiesCanBeInspectedWithoutAWorkingFolder() {
        try (var coordinator = new RepositoryCoordinator((folder, token) -> ready(folder), () -> {})) {
            coordinator.capabilities(); collect(coordinator);
            var reply = assertInstanceOf(RepositoryCoordinator.CapabilitiesReply.class, coordinator.query().reply());
            assertInstanceOf(dev.tuink.project.git.RepositoryCapabilities.Failure.class, reply.result());
        }
    }
    private static void await(CountDownLatch latch) {
        boolean interrupted = false;
        for (;;) try { latch.await(); break; } catch (InterruptedException ignored) { interrupted = true; }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
