package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryWrite;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Replaceable Git reads with captured error ownership and disposal of abandoned plans. */
final class GitReadController implements AutoCloseable {
    interface Host extends GitMessageHost {
        boolean current(RepositorySnapshot.Location location);
        void invalidate();
    }

    @FunctionalInterface interface Job<T> { T run(BooleanSupplier cancelled) throws Exception; }

    private final dev.tuink.workbench.git.GitReadCoordinator reads;
    private final UiSessionState ui;
    private final Host host;

    GitReadController(UiSessionState ui, Host host) {
        this(ui, host, new DocumentIoController());
    }

    GitReadController(UiSessionState ui, Host host, DocumentIoController worker) {
        this.ui = Objects.requireNonNull(ui);
        this.host = Objects.requireNonNull(host);
        this.reads = new dev.tuink.workbench.git.GitReadCoordinator(worker, host::current, host::invalidate);
    }

    <T> void read(RepositorySnapshot.Location location, GitDialogs.State owner, Job<T> job, Consumer<T> accept) {
        read(location, owner, job, accept, false);
    }

    <T> void read(RepositorySnapshot.Location location, GitDialogs.State owner, Job<T> job,
        Consumer<T> accept, boolean background) {
        BooleanSupplier cancelled = begin();
        submit(cancelled, location, () -> job.run(cancelled), result -> {
            if (result.succeeded()) accept.accept(result.value());
            else if (!background) {
                MessageRouting.deliver(result.failure().getMessage(),
                    owner != null && ui.gitDialog == owner && host.dialogVisible(owner),
                    message -> { owner.loading = false; owner.error = message; }, host::error);
            }
        });
    }

    BooleanSupplier begin() { return reads.begin(); }
    <T> void submit(BooleanSupplier cancelled, RepositorySnapshot.Location location, Callable<T> job,
        Consumer<DocumentIoController.Completion<T>> complete) { reads.submit(cancelled, location, job, complete); }
    boolean ready() { return reads.ready(); }
    boolean busy() { return reads.busy(); }
    void collect() { reads.collect(); }
    void cancel() { reads.cancel(); }
    @Override public void close() { reads.close(); }
}
