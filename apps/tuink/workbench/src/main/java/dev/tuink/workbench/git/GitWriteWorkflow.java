package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryWrite;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Durable Git execution and explicit reconciliation; replacing a form never cancels a write. */
public final class GitWriteWorkflow implements AutoCloseable {
    private final RepositoryService service;
    private final RepositoryOperationSession journal;
    private final DocumentIoController worker;
    private final Runnable wakeup;
    private final BooleanSupplier publicationAllowed;
    private final BiConsumer<RepositoryOperationSession.Run, RepositoryWrite.Result> accepted;

    public GitWriteWorkflow(RepositoryService service, RepositoryOperationSession journal, Runnable wakeup,
        BooleanSupplier publicationAllowed, BiConsumer<RepositoryOperationSession.Run, RepositoryWrite.Result> accepted) {
        this(service, journal, new DocumentIoController(), wakeup, publicationAllowed, accepted);
    }
    public GitWriteWorkflow(RepositoryService service, RepositoryOperationSession journal, DocumentIoController worker,
        Runnable wakeup, BooleanSupplier publicationAllowed,
        BiConsumer<RepositoryOperationSession.Run, RepositoryWrite.Result> accepted) {
        this.service = Objects.requireNonNull(service); this.journal = Objects.requireNonNull(journal);
        this.worker = Objects.requireNonNull(worker); this.wakeup = Objects.requireNonNull(wakeup);
        this.publicationAllowed = Objects.requireNonNull(publicationAllowed); this.accepted = Objects.requireNonNull(accepted);
    }
    public void write(RepositoryOperationSession.Run run) {
        worker.submitMutation(() -> {
            try { return service.write(run.operation(), run, run::stopRequested); }
            finally { wakeup.run(); }
        }, completion -> finish(run, completion.succeeded() ? completion.value() : null));
    }
    public void stage(RepositoryOperationSession.Run run) {
        worker.submitMutation(() -> {
            try { return service.stageOperation(run.request(), run, run::stopRequested); }
            finally { wakeup.run(); }
        }, completion -> finishStage(run, completion.succeeded() ? completion.value() : null));
    }
    public boolean check(String operationId) {
        if (worker.busy()) return false;
        var run = journal.recheck(operationId);
        if (run == null) return false;
        if (run.execution() == null) {
            worker.submitMutation(() -> {
                try { return service.checkWrite(run.operation(), run.token()); }
                finally { wakeup.run(); }
            }, completion -> finish(run, completion.succeeded() ? completion.value() : null));
        } else {
            worker.submitMutation(() -> {
                try {
                    var state = service.stageState(run.request(), run.desiredIndexEntry());
                    var previous = run.execution();
                    return new RepositoryStage.Execution(previous.result(), state, previous.stopRequested(), previous.desiredIndexEntry());
                } finally { wakeup.run(); }
            }, completion -> finishStage(run, completion.succeeded() ? completion.value() : null));
        }
        return true;
    }
    private void finishStage(RepositoryOperationSession.Run run, RepositoryStage.Execution execution) {
        if (!publicationAllowed.getAsBoolean()) return;
        if (execution == null) execution = new RepositoryStage.Execution(
            new RepositoryStage.Failure(RepositoryService.Problem.COMMAND_FAILED, "Git operation failed"),
            RepositoryStage.State.unknown("Check the operation result before retrying"), run.stopRequested(), run.desiredIndexEntry());
        if (journal.finish(run, execution)) accepted.accept(run, run.receipt());
    }
    private void finish(RepositoryOperationSession.Run run, RepositoryWrite.Result result) {
        if (!publicationAllowed.getAsBoolean()) return;
        if (result == null) result = RepositoryWrite.Result.unknown("Git result unknown; check before retrying");
        if (journal.finish(run, result)) accepted.accept(run, result);
    }
    public boolean ready() { return worker.ready(); }
    public boolean busy() { return worker.busy(); }
    public void collect() { worker.collect(); }
    public void close(long timeoutNanos) { worker.close(timeoutNanos); }
    @Override public void close() { worker.close(); }
}
