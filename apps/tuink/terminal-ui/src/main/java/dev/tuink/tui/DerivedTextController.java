package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Latest immutable derived work; its independent worker never reserves the foreground input queue. */
final class DerivedTextController implements AutoCloseable {
    private final Supplier<DocumentIoController> workerFactory;
    private final Consumer<IOException> failure;
    private final Runnable wakeup;
    private DocumentIoController worker;
    private Request pending;
    private PreparedTextRead failedWork;
    private boolean closed;

    DerivedTextController(Consumer<IOException> failure, Runnable wakeup) {
        this(failure, wakeup, DocumentIoController::new);
    }

    DerivedTextController(Consumer<IOException> failure, Runnable wakeup, Supplier<DocumentIoController> workerFactory) {
        this.failure = Objects.requireNonNull(failure);
        this.wakeup = Objects.requireNonNull(wakeup);
        this.workerFactory = Objects.requireNonNull(workerFactory);
    }

    boolean busy() { return pending != null; }

    boolean collect() {
        if (pending != null && !pending.current.getAsBoolean()) cancel();
        return worker != null && worker.collect();
    }

    void update(PreparedTextRead work, BooleanSupplier current) {
        if (closed) return;
        if (pending != null && pending.work == work && pending.current.getAsBoolean()) return;
        cancel();
        if (work == null) { failedWork = null; return; }
        if (work == failedWork) return;
        failedWork = null;
        Request request = new Request(work, new StorageOperation(StorageOperation.Phase.STAGING), current);
        pending = request;
        StorageOperation operation = request.operation;
        Runnable signal = wakeup;
        try {
            if (worker == null) worker = workerFactory.get();
            worker.submit(() -> {
                try { work.read(operation); return Boolean.TRUE; }
                finally { signal.run(); }
            }, completion -> {
                if (pending != request) return;
                pending = null;
                if (request.current.getAsBoolean() && !completion.succeeded()) {
                    failedWork = work;
                    failure.accept(completion.failure());
                }
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            failedWork = work;
            failure.accept(new IOException("Cannot start document change-marker preparation", unavailable));
        }
    }

    void cancel() {
        if (pending == null) return;
        pending.operation.requestCancellation();
        pending = null;
        if (worker != null) worker.cancelRead();
    }

    @Override public void close() {
        if (closed) return;
        cancel(); closed = true; failedWork = null;
        if (worker != null) worker.close(0);
    }

    private record Request(PreparedTextRead work, StorageOperation operation, BooleanSupplier current) {}
}
