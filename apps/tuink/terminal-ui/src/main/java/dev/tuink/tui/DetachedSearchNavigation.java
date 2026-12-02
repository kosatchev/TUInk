package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Read-only search navigation with owner admission and no suspension of input. */
final class DetachedSearchNavigation implements AutoCloseable {
    private final Thread owner = Thread.currentThread();
    private final Supplier<DocumentIoController> workerFactory;
    private final Runnable wakeup;
    private DocumentIoController worker;
    private Request pending;
    private boolean closed;

    DetachedSearchNavigation(Runnable wakeup) {
        this(wakeup, DocumentIoController::new);
    }

    DetachedSearchNavigation(Runnable wakeup, Supplier<DocumentIoController> workerFactory) {
        this.wakeup = Objects.requireNonNull(wakeup);
        this.workerFactory = Objects.requireNonNull(workerFactory);
    }

    @FunctionalInterface interface Work<T> {
        T perform(StorageOperation operation) throws IOException;
    }

    /** A newer request immediately revokes the previous request's admission. */
    <T> void perform(Work<T> work, BooleanSupplier current, Consumer<T> accept, Consumer<IOException> failure) {
        perform(work, current, accept, failure, () -> {});
    }

    <T> void perform(Work<T> work, BooleanSupplier current, Consumer<T> accept, Consumer<IOException> failure, Runnable onCancel) {
        requireOwner();
        Objects.requireNonNull(work);
        Objects.requireNonNull(current);
        Objects.requireNonNull(accept);
        Objects.requireNonNull(failure);
        Objects.requireNonNull(onCancel);
        if (closed) return;
        cancel();
        Request request = new Request(new StorageOperation(StorageOperation.Phase.STAGING), current, onCancel);
        pending = request;
        try {
            if (worker == null) worker = Objects.requireNonNull(workerFactory.get());
            worker.submit(() -> {
                try {
                    request.operation.checkCancelled();
                    T value = work.perform(request.operation);
                    request.operation.checkCancelled();
                    return value;
                } finally { wakeup.run(); }
            }, completion -> {
                if (pending != request) return;
                pending = null;
                if (!closed && request.current.getAsBoolean()) {
                    if (completion.succeeded()) accept.accept(completion.value());
                    else failure.accept(completion.failure());
                } else request.onCancel.run();
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            request.onCancel.run();
            failure.accept(new IOException("Cannot start detached search", unavailable));
            wakeup.run();
        }
    }

    boolean busy() { requireOwner(); return pending != null; }

    long nanosUntilWakeup(long now) {
        requireOwner();
        if (pending == null) return -1;
        return worker != null && worker.ready() ? 0 : 20_000_000L;
    }

    /** The guard reads owner state only; the search worker never consults it. */
    boolean collect() {
        requireOwner();
        if (closed) return false;
        if (pending != null && !pending.current.getAsBoolean()) return cancel();
        return worker != null && worker.collect();
    }

    boolean cancel() {
        requireOwner();
        Request previous = pending;
        pending = null;
        if (previous == null) return false;
        previous.operation.requestCancellation();
        previous.onCancel.run();
        if (worker != null) worker.cancelRead();
        wakeup.run();
        return true;
    }

    /** Queue worker-confined cache release behind any abandoned read, without blocking input. */
    void dispose(Runnable release) {
        requireOwner();
        Objects.requireNonNull(release);
        if (worker == null) release.run();
        else worker.dispose(Boolean.TRUE, ignored -> release.run());
    }

    @Override public void close() {
        requireOwner();
        if (closed) return;
        cancel();
        closed = true;
        if (worker != null) worker.close(0);
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Search navigation belongs to its UI owner");
    }

    private record Request(StorageOperation operation, BooleanSupplier current, Runnable onCancel) {}
}
