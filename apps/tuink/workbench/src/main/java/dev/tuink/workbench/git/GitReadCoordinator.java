package dev.tuink.workbench.git;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryWrite;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Replaceable repository reads with generation fences and worker-side disposal of abandoned plans. */
public final class GitReadCoordinator implements AutoCloseable {
    /** A detached result that owns preparations and must release them when publication is revoked. */
    public interface OwnedResult extends AutoCloseable { @Override void close(); }
    private final DocumentIoController worker;
    private final Predicate<RepositorySnapshot.Location> current;
    private final Runnable wakeup;
    private volatile long generation;
    private volatile boolean closed;
    public GitReadCoordinator(DocumentIoController worker, Predicate<RepositorySnapshot.Location> current, Runnable wakeup) {
        this.worker = Objects.requireNonNull(worker); this.current = Objects.requireNonNull(current);
        this.wakeup = Objects.requireNonNull(wakeup);
    }
    public BooleanSupplier begin() {
        cancel();
        long captured = generation;
        return () -> closed || captured != generation;
    }

    /** Custom result adapters retain their own diagnostics, including credential redaction. */
    public <T> void submit(BooleanSupplier cancelled, RepositorySnapshot.Location location, Callable<T> job,
        Consumer<DocumentIoController.Completion<T>> complete) {
        worker.submit(() -> {
            try { return job.call(); }
            finally { wakeup.run(); }
        }, result -> {
            if (cancelled.getAsBoolean() || location != null && !current.test(location))
                worker.dispose(result.value(), GitReadCoordinator::discard);
            else complete.accept(result);
            wakeup.run();
        }, GitReadCoordinator::discard);
        wakeup.run();
    }

    private static void discard(Object value) {
        if (value instanceof RepositoryWrite.Request request) request.close();
        else if (value instanceof OwnedResult owned) owned.close();
    }

    public boolean ready() { return worker.ready(); }
    public boolean busy() { return worker.busy(); }
    public void collect() { worker.collect(); }

    public void cancel() {
        generation++;
        worker.cancelRead();
    }

    @Override public void close() {
        closed = true;
        generation++;
        worker.close(0);
    }
}
