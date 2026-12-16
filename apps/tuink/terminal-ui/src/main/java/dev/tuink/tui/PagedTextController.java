package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Owner-thread input suspension around detached immutable-page preparation.
 * The physical input producer honours {@link #acceptsInput()} for backpressure;
 * queued events are routed only when replayed, preserving tab-switch ordering.
 */
final class PagedTextController implements AutoCloseable {
    private static final int MAX_QUEUED_INPUTS = 256;
    private static final long MAX_QUEUED_BYTES = 1024 * 1024;
    private static final int MAX_RETRY_READS = 64;
    private final Thread owner = Thread.currentThread();
    private final Supplier<BooleanSupplier> captureFence;
    private final Supplier<BooleanSupplier> capturePreparationFence;
    private final Consumer<IOException> failure;
    private final Runnable wakeup;
    private final Supplier<DocumentIoController> workerFactory;
    private final Deque<Input> inputs = new ArrayDeque<>();
    private DocumentIoController worker;
    private Read pending;
    private long queuedBytes;
    private BooleanSupplier preparationFence;
    private int preparationReads;
    private boolean preparationBlocked;
    private boolean closed;

    PagedTextController(Supplier<BooleanSupplier> captureFence, Consumer<IOException> failure, Runnable wakeup) {
        this(captureFence, captureFence, failure, wakeup, DocumentIoController::new);
    }

    PagedTextController(Supplier<BooleanSupplier> captureFence, Supplier<BooleanSupplier> capturePreparationFence,
        Consumer<IOException> failure, Runnable wakeup) {
        this(captureFence, capturePreparationFence, failure, wakeup, DocumentIoController::new);
    }

    PagedTextController(Supplier<BooleanSupplier> captureFence, Consumer<IOException> failure, Runnable wakeup,
        Supplier<DocumentIoController> workerFactory) {
        this(captureFence, captureFence, failure, wakeup, workerFactory);
    }

    PagedTextController(Supplier<BooleanSupplier> captureFence, Supplier<BooleanSupplier> capturePreparationFence,
        Consumer<IOException> failure, Runnable wakeup, Supplier<DocumentIoController> workerFactory) {
        this.captureFence = Objects.requireNonNull(captureFence);
        this.capturePreparationFence = Objects.requireNonNull(capturePreparationFence);
        this.failure = Objects.requireNonNull(failure);
        this.wakeup = Objects.requireNonNull(wakeup);
        this.workerFactory = Objects.requireNonNull(workerFactory);
    }

    /** Includes a suspended input, even after its page has finished and awaits owner replay. */
    boolean busy() { requireOwner(); return pending != null || !inputs.isEmpty(); }

    /** A command or its queued input still depends on the state captured before a worker read. */
    boolean inputSuspended() {
        requireOwner();
        return pending != null && (pending.command || !inputs.isEmpty());
    }

    /** Ready local input needs another owner turn without a physical-read retry delay. */
    boolean readyToReplay() { requireOwner(); return pending == null && !inputs.isEmpty(); }

    /** Only completed work may request an immediate owner turn. */
    boolean hasImmediateWork() { requireOwner(); return readyToReplay() || worker != null && worker.ready(); }

    String caption(long nowNanos) {
        requireOwner();
        if (pending == null || !pending.command) return "";
        var progress = pending.operation.snapshot();
        long seconds = Math.max(0L, nowNanos - pending.started) / 1_000_000_000L;
        long mib = progress.completedBytes() / (1024 * 1024);
        return "Preparing document: " + seconds + "s" + (mib == 0 ? "" : ", " + mib + " MiB processed") + UiSymbols.label(" — Esc cancels");
    }

    boolean acceptsInput() {
        requireOwner();
        return !closed && inputs.size() < MAX_QUEUED_INPUTS && queuedBytes < MAX_QUEUED_BYTES;
    }

    void executeInput(Runnable action, long retainedBytes) {
        requireOwner();
        if (closed) return;
        Input input = new Input(Objects.requireNonNull(action), Math.max(64L, retainedBytes));
        if (busy()) enqueueLast(input);
        else attempt(input);
    }

    /** A derived preparation/render pass has no input to replay and cannot publish document edits. */
    boolean prepare(TextReadPendingException missing) {
        requireOwner();
        if (closed || preparationBlocked()) return false;
        // Repeated frame requests during one physical read are the same attempt.
        if (pending != null) return true;
        if (preparationFence == null) preparationFence = capturePreparationFence.get();
        if (++preparationReads > MAX_RETRY_READS) {
            preparationBlocked = true;
            failure.accept(new IOException("Cannot prepare this document view within the page-cache limit; change the view and retry"));
            wakeup.run();
            return false;
        }
        read(Objects.requireNonNull(missing, "missing").work(), preparationFence);
        return pending != null;
    }

    /** A stable view must not keep loading mutually evicting pages forever. */
    boolean preparationBlocked() {
        requireOwner();
        if (preparationFence != null && !preparationFence.getAsBoolean()) resetPreparation();
        return preparationBlocked;
    }

    /** Only a completed frame proves that its complete page working set converged. */
    void preparationSucceeded() { resetPreparation(); }

    /** Explicit input, navigation, and layout changes start a fresh render cohort. */
    void resetPreparation() {
        requireOwner();
        preparationFence = null;
        preparationReads = 0;
        preparationBlocked = false;
    }

    @FunctionalInterface interface DetachedWork<T> {
        T perform(StorageOperation operation) throws IOException;
    }

    /** A command suspends later input while its immutable work runs on the same lazy page worker. */
    <T> void perform(DetachedWork<T> work, Consumer<T> accept) {
        requireOwner();
        if (closed || pending != null) throw new IllegalStateException("Detached text work is unavailable");
        Read request = new Read(new StorageOperation(StorageOperation.Phase.STAGING), captureFence.get(), System.nanoTime(), true);
        pending = request;
        StorageOperation operation = request.operation;
        Runnable signal = wakeup;
        try {
            ensureWorker();
            worker.submit(() -> {
                try { return work.perform(operation); }
                finally { signal.run(); }
            }, completion -> {
                if (pending != request) return;
                pending = null;
                if (!request.current.getAsBoolean()) {
                    inputs.clear(); queuedBytes = 0;
                } else if (!completion.succeeded()) {
                    inputs.clear(); queuedBytes = 0;
                    failure.accept(completion.failure());
                } else {
                    // Acceptance can itself need a resident endpoint. Retain this
                    // bounded receipt and retry acceptance, never repeat the scan.
                    attempt(new Input(() -> accept.accept(completion.value()), 128));
                }
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            inputs.clear(); queuedBytes = 0;
            failure.accept(new IOException("Cannot start detached text preparation", unavailable));
        }
    }

    /** Collect at most one receipt and replay at most one input before the next frame. */
    void collect() {
        requireOwner();
        if (closed) return;
        if (pending != null && !pending.current.getAsBoolean()) cancel();
        if (worker != null) worker.collect();
        if (pending == null && !inputs.isEmpty()) {
            Input input = inputs.removeFirst();
            queuedBytes -= input.bytes;
            attempt(input);
            wakeup.run();
        }
    }

    /** Escape/quit or retirement deliberately revokes the suspended input cohort. */
    void cancel() {
        requireOwner();
        Read abandoned = pending;
        pending = null;
        inputs.clear();
        queuedBytes = 0;
        resetPreparation();
        if (abandoned != null) {
            abandoned.operation.requestCancellation();
            if (worker != null) worker.cancelRead();
        }
        wakeup.run();
    }

    private void attempt(Input input) {
        BooleanSupplier unchanged = captureFence.get();
        try {
            input.action.run();
        } catch (TextReadPendingException missing) {
            // A host action can publish a command and then miss while deriving UI state.
            // Its text must never be applied twice. Only wholly unpublished input is replayed.
            if (unchanged.getAsBoolean()) {
                if (++input.reads > MAX_RETRY_READS) {
                    inputs.clear(); queuedBytes = 0;
                    failure.accept(new IOException("This operation requires detached text preparation; nothing changed"));
                    return;
                }
                inputs.addFirst(input);
                queuedBytes += input.bytes;
            }
            read(missing.work(), captureFence.get());
        }
    }

    private void enqueueLast(Input input) {
        // One already decoded event may exceed the byte watermark. No input is dropped;
        // the next physical poll is withheld until replay creates room again.
        inputs.addLast(input);
        queuedBytes += input.bytes;
    }

    private void read(PreparedTextRead work, BooleanSupplier current) {
        if (pending != null) return;
        Read request = new Read(new StorageOperation(StorageOperation.Phase.STAGING), current, System.nanoTime(), false);
        pending = request;
        StorageOperation operation = request.operation;
        Runnable signal = wakeup;
        try {
            ensureWorker();
            worker.submit(() -> {
                try {
                    work.read(operation);
                    operation.checkCancelled();
                    return Boolean.TRUE;
                } finally {
                    signal.run();
                }
            }, completion -> {
                if (pending != request) return;
                pending = null;
                if (!request.current.getAsBoolean()) {
                    inputs.clear(); queuedBytes = 0;
                } else if (!completion.succeeded()) {
                    inputs.clear(); queuedBytes = 0;
                    failure.accept(completion.failure());
                }
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            inputs.clear(); queuedBytes = 0;
            failure.accept(new IOException("Cannot start text page preparation", unavailable));
        }
    }

    private void ensureWorker() {
        if (worker == null) worker = Objects.requireNonNull(workerFactory.get());
    }

    @Override public void close() {
        requireOwner();
        if (closed) return;
        cancel();
        closed = true;
        if (worker != null) worker.close(0);
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Paged text belongs to the UI owner");
    }

    private static final class Input {
        private final Runnable action;
        private final long bytes;
        private int reads;
        private Input(Runnable action, long bytes) { this.action = action; this.bytes = bytes; }
    }

    private record Read(StorageOperation operation, BooleanSupplier current, long started, boolean command) {}
}
