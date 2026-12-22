package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.DocumentSaveSubject;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Bounded, detached presence checks. Observations never authorize writes or change a document. */
public final class ResourcePresenceObserver implements AutoCloseable {
    public enum Presence { PRESENT, MISSING, DENIED, UNKNOWN }

    public record Observation(ObservedFile file, Presence presence) {}

    @FunctionalInterface
    public interface Probe { void inspect(Path path) throws IOException; }

    private record Pending(ObservedFile file, boolean confirmation, FutureTask<Presence> task) {}

    private final Thread owner = Thread.currentThread();
    private final Executor executor;
    private final ExecutorService worker;
    private final Probe probe;
    private final BooleanSupplier windowBusy;
    private Pending pending;
    private ObservedFile queued;
    private boolean closed;

    public ResourcePresenceObserver() { this(() -> false); }

    public ResourcePresenceObserver(BooleanSupplier windowBusy) {
        this(new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "tuink-resource-presence");
            thread.setDaemon(true);
            return thread;
        }), true, path -> Files.readAttributes(path, BasicFileAttributes.class), windowBusy);
    }

    public ResourcePresenceObserver(Executor executor, boolean owned, Probe probe, BooleanSupplier windowBusy) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.worker = owned ? (ExecutorService) executor : null;
        this.probe = Objects.requireNonNull(probe, "probe");
        this.windowBusy = Objects.requireNonNull(windowBusy, "windowBusy");
    }

    /** Captures owner state only. While a stat is outstanding, only the latest additional request is retained. */
    public void schedule(DocumentSaveSubject subject) {
        requireOwner();
        Objects.requireNonNull(subject, "subject");
        if (closed) return;
        var next = ObservedFile.existing(subject);
        if (next == null) return;
        if (pending != null && next.sameAs(pending.file())) { queued = null; return; }
        if (next.sameAs(queued)) return;
        queued = next;
        startNext();
    }

    /** A content read may have seen the gap during a replacement. Verify only the path. */
    void confirmMissing(ObservedFile file) {
        requireOwner();
        if (closed || !file.current()) return;
        if (pending == null && !windowBusy.getAsBoolean()) {
            start(file, true);
        } else if (queued == null && (pending == null || !file.sameAs(pending.file()))) {
            // Keep a newer activation ahead of an older content result.
            queued = file;
        }
    }

    /** MISSING needs two independent observations, separated by an owner turn. */
    public List<Observation> poll() {
        requireOwner();
        if (closed) return List.of();
        if (windowBusy.getAsBoolean()) {
            if (pending != null && pending.confirmation()) invalidatePending();
            return List.of();
        }
        Observation observed = null;
        if (pending != null && pending.task().isDone()) {
            Pending completed = pending;
            pending = null;
            Presence presence;
            try { presence = completed.task().get(); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                presence = Presence.UNKNOWN;
            } catch (ExecutionException | java.util.concurrent.CancellationException failed) {
                presence = Presence.UNKNOWN;
            }
            var file = completed.file();
            if (file.current()) {
                if (presence == Presence.MISSING && !completed.confirmation()) {
                    start(file, true);
                } else {
                    observed = new Observation(file, presence);
                }
            }
        }
        startNext();
        return observed == null ? List.of() : List.of(observed);
    }

    public boolean busy() { requireOwner(); return !closed && (pending != null || queued != null); }

    /** A file replacement can leave the binding and document revision unchanged.
     * Discard even a completed stat and retry the newest request when the owner is idle. */
    public void invalidatePending() {
        requireOwner();
        if (pending == null) return;
        if (queued == null) queued = pending.file();
        pending.task().cancel(true);
        pending = null;
    }

    private void startNext() {
        if (closed || pending != null || queued == null || windowBusy.getAsBoolean()) return;
        var file = queued;
        queued = null;
        if (file.current()) start(file, false);
    }

    private void start(ObservedFile file, boolean confirmation) {
        // The worker captures only a path and a probe, not a document, presentation or this observer.
        Path path = file.path();
        Probe inspector = probe;
        FutureTask<Presence> task = new FutureTask<>(() -> inspect(inspector, path));
        pending = new Pending(file, confirmation, task);
        try { executor.execute(task); }
        catch (RuntimeException | OutOfMemoryError unavailable) { task.cancel(false); }
    }

    private static Presence inspect(Probe probe, Path path) {
        try { probe.inspect(path); return Presence.PRESENT; }
        catch (NoSuchFileException missing) { return Presence.MISSING; }
        catch (AccessDeniedException | SecurityException denied) { return Presence.DENIED; }
        catch (IOException | RuntimeException unavailable) { return Presence.UNKNOWN; }
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Resource presence belongs to its owner thread");
    }

    /** A stalled filesystem call must not hold terminal cleanup or retain a document callback. */
    @Override public void close() {
        requireOwner();
        if (closed) return;
        closed = true;
        if (pending != null) pending.task().cancel(true);
        pending = null;
        queued = null;
        if (worker != null) worker.shutdownNow();
    }
}
