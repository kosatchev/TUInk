package dev.tuink.workbench.concurrent;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** Shared owner-thread scheduling, generation fences and detached bounded event delivery. */
public final class SearchCoordinator<E, P> implements AutoCloseable {
    @FunctionalInterface public interface Work<E> { void run(BooleanSupplier cancelled, Consumer<E> events); }
    private static final long DEBOUNCE = TimeUnit.MILLISECONDS.toNanos(200);
    private static final long POLL = TimeUnit.MILLISECONDS.toNanos(20);
    private record Reply<E>(long generation, E event) {}
    private static final class Run<P> {
        final long generation;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicReference<P> progress = new AtomicReference<>();
        volatile boolean done;
        boolean terminal;
        Run(long generation) { this.generation = generation; }
    }
    private final Thread owner = Thread.currentThread();
    private final SearchWorker worker;
    private final boolean ownsWorker;
    private final Runnable wakeup;
    private final Function<E, P> progressOf;
    private final Predicate<E> terminal;
    private final Consumer<E> accept;
    private final Consumer<P> acceptProgress;
    private final Runnable incomplete;
    private final ArrayBlockingQueue<Reply<E>> replies = new ArrayBlockingQueue<>(16);
    private Run<P> run;
    private long generation, resultGeneration = -1, due = Long.MIN_VALUE;
    private boolean pending, running, closed;

    public SearchCoordinator(SearchWorker worker, Runnable wakeup, Function<E, P> progressOf, Predicate<E> terminal,
                      Consumer<E> accept, Consumer<P> acceptProgress, Runnable incomplete) {
        this.ownsWorker = worker == null;
        this.worker = worker == null ? new SearchWorker() : worker;
        this.wakeup = Objects.requireNonNull(wakeup); this.progressOf = Objects.requireNonNull(progressOf);
        this.terminal = Objects.requireNonNull(terminal); this.accept = Objects.requireNonNull(accept);
        this.acceptProgress = Objects.requireNonNull(acceptProgress); this.incomplete = Objects.requireNonNull(incomplete);
    }
    public long generation() { requireOwner(); return generation; }
    public long resultGeneration() { requireOwner(); return resultGeneration; }
    public boolean pending() { return pending; }
    public boolean running() { return running; }
    public boolean scheduled() { return due != Long.MIN_VALUE; }
    public void authorizeResults() { requireOwner(); resultGeneration = generation; }
    public void clearResults() { requireOwner(); resultGeneration = -1; }
    public void schedule(long now, boolean immediate, boolean automatic, boolean eligible) {
        requireOwner(); pending = !closed && eligible && (immediate || automatic);
        due = pending ? now + (immediate ? 0 : DEBOUNCE) : Long.MIN_VALUE;
    }
    public void revoke() {
        requireOwner(); generation++;
        if (run != null) run.cancelled.set(true);
        replies.clear(); pending = false; running = false; due = Long.MIN_VALUE;
    }
    public boolean ready(long now) {
        requireOwner(); return !closed && run == null && worker.idle() && due != Long.MIN_VALUE && now - due >= 0;
    }
    public void start(Work<E> work) {
        requireOwner();
        if (closed || run != null || !worker.idle()) throw new IllegalStateException("Search is not ready");
        due = Long.MIN_VALUE; pending = false; running = true; resultGeneration = generation;
        Run<P> started = new Run<>(generation); run = started;
        var progressAdapter = progressOf;
        var queue = replies;
        Runnable signal = wakeup;
        try {
            worker.execute(() -> {
                try {
                    work.run(started.cancelled::get, event -> {
                        if (started.cancelled.get()) throw new CancellationException();
                        P progress = progressAdapter.apply(event);
                        if (progress != null) { started.progress.set(progress); return; }
                        try {
                            while (!started.cancelled.get()) {
                                if (queue.offer(new Reply<>(started.generation, event), 50, TimeUnit.MILLISECONDS)) {
                                    signal.run(); return;
                                }
                            }
                            throw new CancellationException();
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt(); throw new CancellationException();
                        }
                    });
                } catch (CancellationException stopped) {
                    // The owner revoked publication; completion is represented by its explicit state transition.
                } finally { started.done = true; }
            }, signal);
        } catch (RuntimeException failure) { run = null; running = false; throw failure; }
    }
    public boolean collect() {
        requireOwner(); boolean changed = false;
        if (run != null && run.generation == generation && !run.cancelled.get()) {
            P progress = run.progress.getAndSet(null);
            if (progress != null) { acceptProgress.accept(progress); changed = true; }
        }
        for (int index = 0; index < 4; index++) {
            Reply<E> reply = replies.poll(); if (reply == null) break;
            if (reply.generation() != generation) continue;
            if (terminal.test(reply.event())) {
                if (run != null) run.terminal = true;
                running = false; pending = false;
            }
            accept.accept(reply.event()); changed = true;
        }
        if (run != null && run.done && replies.isEmpty()) {
            if (run.generation == generation && !run.cancelled.get() && !run.terminal) incomplete.run();
            run = null; running = false; changed = true;
        }
        return changed;
    }
    public long nanosUntilWakeup(long now) {
        requireOwner(); if (closed) return -1L;
        long poll = run != null || !replies.isEmpty() ? POLL : -1L;
        if (due == Long.MIN_VALUE) return poll;
        long delay = Math.max(0L, due - now);
        if ((run != null || !worker.idle()) && delay == 0) return POLL;
        return poll < 0 ? delay : Math.min(poll, delay);
    }
    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Search owner thread required");
    }
    @Override public void close() {
        requireOwner(); closed = true; revoke(); if (ownsWorker) worker.close();
    }
}
