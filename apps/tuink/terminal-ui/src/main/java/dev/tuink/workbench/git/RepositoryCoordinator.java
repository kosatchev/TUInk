package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositoryComparison;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Window-owned repository workflow. No terminal controls, focus, paths or document mutations. */
public final class RepositoryCoordinator implements AutoCloseable {
    private static final long REFRESH_INTERVAL = 30_000_000_000L;
    public record Observation(String workingFolder, long generation, boolean refreshing,
        RepositoryService.Result result, long completedAtNanos) {}
    private record Request(String folder, long generation, AtomicBoolean cancelled) {}
    private record Completion(Request request, RepositoryService.Result result) {}
    public record ComparisonObservation(long id, long generation, boolean loading, RepositoryComparison.Result result) {}
    private record ComparisonTask(long id, long generation, RepositoryComparison.Request request, AtomicBoolean cancelled) {}
    private record ComparisonCompletion(ComparisonTask request, RepositoryComparison.Result result) {}
    private final Thread owner = Thread.currentThread();
    private final RepositoryService service;
    private final Runnable wakeup;
    private final Object mailbox = new Object();
    private final AtomicReference<Completion> completion = new AtomicReference<>();
    private final AtomicReference<ComparisonCompletion> comparisonCompletion = new AtomicReference<>();
    private final Thread worker;
    private volatile boolean closed;
    private Request pending, running, submitted;
    private ComparisonTask pendingComparison, runningComparison, submittedComparison;
    private RepositoryComparison.Result comparisonResult;
    private long comparisonId;
    private String folder;
    private long contextGeneration = Long.MIN_VALUE, generation, completedAt, nextRefresh;
    private boolean requested, visible, workerStarted;
    private RepositoryService.Result result;

    public RepositoryCoordinator(RepositoryService service, Runnable wakeup) {
        this.service = Objects.requireNonNull(service); this.wakeup = Objects.requireNonNull(wakeup);
        worker = new Thread(this::work, "tuink-repository"); worker.setDaemon(true);
    }
    public void context(String workingFolder, long projectGeneration) {
        requireOwner();
        if (closed) return;
        if (contextGeneration == projectGeneration && Objects.equals(folder, workingFolder)) return;
        revoke(); folder = workingFolder; contextGeneration = projectGeneration;
        result = null; completedAt = 0; nextRefresh = 0; requested = workingFolder != null;
    }
    public void refresh() { requireOwner(); if (!closed && folder != null) requested = true; }
    public Observation observation() { requireOwner(); return new Observation(folder, generation, submitted != null || requested, result, completedAt); }
    public long compare(RepositoryComparison.Request request) {
        requireOwner(); cancelComparison();
        if (closed || folder == null) return comparisonId;
        var task = new ComparisonTask(comparisonId, generation, Objects.requireNonNull(request), new AtomicBoolean());
        submittedComparison = task;
        synchronized (mailbox) { pendingComparison = task; mailbox.notifyAll(); }
        if (!workerStarted) { workerStarted = true; worker.start(); }
        return comparisonId;
    }
    public void cancelComparison() {
        requireOwner(); comparisonId++; comparisonResult = null;
        synchronized (mailbox) {
            if (pendingComparison != null) pendingComparison.cancelled().set(true);
            if (runningComparison != null) runningComparison.cancelled().set(true);
            pendingComparison = null;
        }
        if (submittedComparison != null) submittedComparison.cancelled().set(true);
        submittedComparison = null; comparisonCompletion.set(null);
    }
    public ComparisonObservation comparison() {
        requireOwner(); return new ComparisonObservation(comparisonId, generation, submittedComparison != null, comparisonResult);
    }
    public boolean ready() { return completion.get() != null || comparisonCompletion.get() != null; }
    public boolean tick(long now, boolean visible) {
        requireOwner(); if (closed) return false;
        boolean changed = this.visible != visible; this.visible = visible;
        var comparison = comparisonCompletion.getAndSet(null);
        if (comparison != null && comparison.request() == submittedComparison && comparison.request().generation() == generation
            && !comparison.request().cancelled().get()) {
            submittedComparison = null; comparisonResult = comparison.result(); changed = true;
        }
        var finished = completion.getAndSet(null);
        if (finished != null && finished.request() == submitted && finished.request().generation() == generation
            && !finished.request().cancelled().get()) {
            submitted = null;
            result = finished.result();
            completedAt = now; nextRefresh = now + REFRESH_INTERVAL; changed = true;
        }
        if (folder != null && submitted == null && (requested || visible && now - nextRefresh >= 0)) {
            requested = false;
            var request = new Request(folder, generation, new AtomicBoolean());
            submitted = request;
            synchronized (mailbox) {
                if (pending != null) pending.cancelled().set(true);
                pending = request; mailbox.notifyAll();
            }
            if (!workerStarted) { workerStarted = true; worker.start(); }
            changed = true;
        }
        return changed;
    }
    public long nanosUntilWakeup(long now) {
        requireOwner();
        if (closed || folder == null || submitted != null) return -1;
        if (requested) return 0;
        return visible ? Math.max(0, nextRefresh - now) : -1;
    }
    private void work() {
        while (!closed) {
            Request request; ComparisonTask comparison;
            synchronized (mailbox) {
                while (pending == null && pendingComparison == null && !closed) {
                    try { mailbox.wait(); } catch (InterruptedException interrupted) { if (closed) return; }
                }
                if (closed) return;
                comparison = pendingComparison;
                if (comparison != null) { pendingComparison = null; runningComparison = comparison; request = null; }
                else { request = pending; pending = null; running = request; }
            }
            Thread.interrupted();
            if (comparison != null) {
                RepositoryComparison.Result value;
                try { value = service.compare(comparison.request(), comparison.cancelled()::get); }
                catch (RuntimeException failure) { value = new RepositoryComparison.Failure(RepositoryService.Problem.COMMAND_FAILED, "Repository comparison failed"); }
                catch (OutOfMemoryError exhausted) { value = new RepositoryComparison.Failure(RepositoryService.Problem.OUTPUT_LIMIT, "Not enough memory to read Git Diff"); }
                synchronized (mailbox) {
                    runningComparison = null;
                    if (!closed && !comparison.cancelled().get()) comparisonCompletion.set(new ComparisonCompletion(comparison, value));
                }
                if (!closed && !comparison.cancelled().get()) wakeup.run();
                continue;
            }
            RepositoryService.Result value;
            try { value = service.status(request.folder(), request.cancelled()::get); }
            catch (RuntimeException failure) { value = new RepositoryService.Failure(RepositoryService.Problem.COMMAND_FAILED, "Repository query failed"); }
            catch (OutOfMemoryError exhausted) { value = new RepositoryService.Failure(RepositoryService.Problem.OUTPUT_LIMIT, "Not enough memory to read Git status"); }
            synchronized (mailbox) {
                running = null;
                if (!closed && !request.cancelled().get()) completion.set(new Completion(request, value));
            }
            if (!closed && !request.cancelled().get()) wakeup.run();
        }
    }
    private void revoke() {
        generation++;
        cancelComparison();
        synchronized (mailbox) {
            if (pending != null) pending.cancelled().set(true);
            if (running != null) running.cancelled().set(true);
            pending = null;
        }
        if (submitted != null) submitted.cancelled().set(true);
        submitted = null; requested = false; completion.set(null);
    }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("Repository coordinator is owner-thread only"); }
    @Override public void close() {
        requireOwner(); if (closed) return; closed = true; revoke();
        synchronized (mailbox) { mailbox.notifyAll(); }
        if (workerStarted) worker.interrupt();
    }
}
