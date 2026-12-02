package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitWriteWorkflowTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static final RepositorySnapshot.Head HEAD = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0);
    private record Request() implements RepositoryWrite.Request {
        public RepositorySnapshot.Location location() { return LOCATION; }
        public RepositorySnapshot.Head head() { return HEAD; }
        public String label() { return "Write"; }
        public String target() { return "file"; }
    }
    private static class Service implements RepositoryService {
        final AtomicInteger writes = new AtomicInteger(), checks = new AtomicInteger();
        public Result status(String folder, BooleanSupplier cancelled) { throw new AssertionError("No discovery during execution"); }
        public RepositoryWrite.Result write(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
            writes.incrementAndGet(); return RepositoryWrite.Result.unknown("Lost acknowledgement");
        }
        public RepositoryWrite.Result checkWrite(RepositoryWrite.Request request, String token) {
            checks.incrementAndGet();
            return new RepositoryWrite.Result(RepositoryStage.Outcome.APPLIED, null, "receipt", "Applied", "", false, true, List.of());
        }
    }
    @Test void unknownOutcomeRequiresExplicitReconciliationAndNeverRepeatsTheWrite() {
        var service = new Service(); var tasks = new ArrayDeque<Runnable>();
        var receipts = new ArrayList<RepositoryWrite.Result>();
        try (var journal = new RepositoryOperationSession(() -> {});
             var workflow = new GitWriteWorkflow(service, journal, new DocumentIoController(tasks::add), () -> {}, () -> true,
                 (run, receipt) -> receipts.add(receipt))) {
            var run = journal.start(new Request(), 1024); workflow.write(run);
            assertFalse(workflow.check(run.id())); tasks.remove().run(); workflow.collect();
            assertEquals(RepositoryStage.Outcome.UNKNOWN, receipts.get(0).outcome()); assertTrue(journal.view().canCheck());
            assertTrue(workflow.check(run.id())); tasks.remove().run(); workflow.collect();
            assertEquals(RepositoryStage.Outcome.APPLIED, receipts.get(1).outcome());
            assertEquals(1, service.writes.get()); assertEquals(1, service.checks.get()); assertFalse(journal.view().canCheck());
        }
    }
    @Test void aWorkerFailureProducesAnUnknownReceiptThatCanBeChecked() {
        var service = new Service() {
            @Override public RepositoryWrite.Result write(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
                throw new IllegalStateException("Disconnected");
            }
        };
        try (var journal = new RepositoryOperationSession(() -> {});
             var workflow = new GitWriteWorkflow(service, journal, new DocumentIoController(Runnable::run), () -> {}, () -> true, (run, receipt) -> {})) {
            var run = journal.start(new Request(), 1024); workflow.write(run); workflow.collect();
            assertEquals(RepositoryStage.Outcome.UNKNOWN, run.receipt().outcome()); assertTrue(journal.view().canCheck());
        }
    }
    @Test void shutdownCollectsAReadyReceiptBeforeReturning() {
        var receipts = new ArrayList<RepositoryWrite.Result>();
        try (var journal = new RepositoryOperationSession(() -> {})) {
            var workflow = new GitWriteWorkflow(new Service(), journal, new DocumentIoController(Runnable::run), () -> {}, () -> true,
                (run, receipt) -> receipts.add(receipt));
            workflow.write(journal.start(new Request(), 1024));
            assertTrue(receipts.isEmpty()); workflow.close(0);
            assertEquals(1, receipts.size()); assertFalse(workflow.busy());
        }
    }
}
