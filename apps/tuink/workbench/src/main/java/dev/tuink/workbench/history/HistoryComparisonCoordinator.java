package dev.tuink.workbench.history;

import dev.tuink.editor.diff.TextComparison;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** One bounded latest-request worker. It has no repository, terminal or filesystem dependency. */
public final class HistoryComparisonCoordinator implements AutoCloseable {
    public record Result(long id, TextComparison text, String failure) {}
    private record Request(long id, FileVersion before, FileVersion after, AtomicBoolean cancelled) {}
    private final Thread owner = Thread.currentThread();
    private final Object mailbox = new Object();
    private final AtomicReference<Result> completed = new AtomicReference<>();
    private final Runnable wakeup;
    private final FileVersionComparison comparison;
    private final Thread worker;
    private volatile boolean closed;
    private boolean started;
    private long sequence;
    private Request pending, running;
    public HistoryComparisonCoordinator(Runnable wakeup, FileVersionComparison comparison) {
        this.comparison = java.util.Objects.requireNonNull(comparison);
        this.wakeup = wakeup;
        worker = new Thread(this::work, "tuink-history-comparison"); worker.setDaemon(true);
    }
    public long compare(FileVersion before, FileVersion after) {
        requireOwner(); cancel();
        if (closed) return sequence;
        synchronized (mailbox) { pending = new Request(sequence, before, after, new AtomicBoolean()); mailbox.notifyAll(); }
        if (!started) { started = true; worker.start(); }
        return sequence;
    }
    public void cancel() {
        requireOwner(); sequence++;
        synchronized (mailbox) {
            if (pending != null) pending.cancelled().set(true);
            if (running != null) running.cancelled().set(true);
            pending = null;
            // Publication uses this same monitor: cancellation must clear the result inside it.
            completed.set(null);
        }
    }
    public boolean ready() { return completed.get() != null; }
    public Result take() { requireOwner(); return completed.getAndSet(null); }
    private void work() {
        while (!closed) {
            Request request;
            synchronized (mailbox) {
                while (pending == null && !closed) try { mailbox.wait(); } catch (InterruptedException interrupted) { if (closed) return; }
                if (closed) return;
                request = pending; pending = null; running = request;
            }
            Thread.interrupted();
            Result result;
            try { result = new Result(request.id(), comparison.compare(request.before(), request.after(), request.cancelled()::get), ""); }
            catch (IOException | RuntimeException failed) {
                result = new Result(request.id(), null, failed.getMessage() == null ? "Cannot read this version" : failed.getMessage());
            } catch (OutOfMemoryError unavailable) { result = new Result(request.id(), null, "Not enough memory to compare file versions"); }
            synchronized (mailbox) {
                running = null;
                if (!closed && !request.cancelled().get()) completed.set(result);
            }
            if (!closed && !request.cancelled().get()) wakeup.run();
        }
    }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("History coordinator is owner-thread only"); }
    @Override public void close() {
        requireOwner(); if (closed) return; closed = true; cancel();
        synchronized (mailbox) { mailbox.notifyAll(); }
        if (started) worker.interrupt();
    }
}
