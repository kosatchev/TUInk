package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class GitReadCoordinatorTest {
    @Test void aCompletedOwnedResultIsDisposedOnceWhenCancelledBeforePublication() {
        var tasks = new ArrayDeque<Runnable>(); var closes = new AtomicInteger();
        try(var reads = new GitReadCoordinator(new DocumentIoController(tasks::add), location -> true, () -> {})) {
            var token = reads.begin();
            reads.submit(token, null, () -> (GitReadCoordinator.OwnedResult) closes::incrementAndGet, result -> fail("Cancelled read must not publish"));
            tasks.remove().run(); reads.cancel();
            assertEquals(0, closes.get()); tasks.remove().run(); assertEquals(1, closes.get());
            reads.collect(); assertTrue(tasks.isEmpty());
        }
    }
    @Test void aChangedRepositoryDisposesTheOwnedResultInsteadOfPublishingIt() {
        var tasks = new ArrayDeque<Runnable>(); var closes = new AtomicInteger(); var current = new AtomicBoolean(true);
        var location = new dev.tuink.project.git.RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
        try(var reads = new GitReadCoordinator(new DocumentIoController(tasks::add), ignored -> current.get(), () -> {})) {
            var token = reads.begin();
            reads.submit(token, location, () -> (GitReadCoordinator.OwnedResult) closes::incrementAndGet, result -> fail("Changed context must not publish"));
            tasks.remove().run(); current.set(false); reads.collect(); tasks.remove().run(); assertEquals(1, closes.get());
        }
    }
}
