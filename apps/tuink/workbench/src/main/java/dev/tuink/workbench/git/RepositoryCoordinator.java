package dev.tuink.workbench.git;

import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.project.git.RepositoryFileHistory;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Window-owned repository workflow. No terminal controls, focus, paths or document mutations. */
public final class RepositoryCoordinator implements AutoCloseable {
    private long refreshInterval = 30_000_000_000L;
    public record Observation(String workingFolder, long generation, boolean refreshing,
        RepositoryService.Result result, long completedAtNanos) {}
    private record Request(String folder, long generation, AtomicBoolean cancelled) {}
    private record Completion(Request request, RepositoryService.Result result) {}
    public record ComparisonObservation(long id, long generation, boolean loading, RepositoryComparison.Result result) {}
    public sealed interface Reply permits DiffReply, BranchesReply, ChangesReply, BranchFileReply, HistoryReply, CommitFilesReply, CommitDiffReply, HistoricalFileReply, FileHistoryReply, DeletedFileReply, CapabilitiesReply,TreeFileReply,StashFileReply {}
    public record StashFileReply(dev.tuink.project.git.RepositoryStash.FileResult result) implements Reply {}
    public long stashFile(dev.tuink.project.git.RepositoryStash.FileRequest request) {
        return submit((service,token)->new StashFileReply(service.stashFile(request,token)),
            (problem,text)->new StashFileReply(new dev.tuink.project.git.RepositoryStash.Failure(problem,text)),true);
    }
    public record TreeFileReply(dev.tuink.project.git.RepositoryInspect.FileResult result) implements Reply {}
    public long compareTreeFile(dev.tuink.project.git.RepositoryInspect.TreeFile request){
        return submit((service,token)->new TreeFileReply(service.compareTreeFile(request,token)),
            (problem,text)->new TreeFileReply(new dev.tuink.project.git.RepositoryInspect.Failure(problem,text)),true);
    }
    public record CapabilitiesReply(dev.tuink.project.git.RepositoryCapabilities.Result result) implements Reply {}
    public record DiffReply(RepositoryComparison.Result result) implements Reply {}
    public record BranchesReply(RepositoryBranches.CatalogResult result) implements Reply {}
    public record ChangesReply(RepositoryBranches.ComparisonResult result) implements Reply {}
    public record BranchFileReply(RepositoryBranches.FileResult result) implements Reply {}
    public record HistoryReply(RepositoryHistory.PageResult result) implements Reply {}
    public record CommitFilesReply(RepositoryHistory.FilesResult result) implements Reply {}
    public record CommitDiffReply(RepositoryHistory.DiffResult result) implements Reply {}
    public record HistoricalFileReply(RepositoryHistory.VersionResult result) implements Reply {}
    public record DeletedFileReply(dev.tuink.project.git.RepositoryDeletedFile.Result result) implements Reply {}
    public record FileHistoryReply(RepositoryFileHistory.PageResult result) implements Reply {}
    public record QueryObservation(long id, long generation, boolean loading, Reply reply) {}
    @FunctionalInterface private interface Work { Reply read(RepositoryService service, java.util.function.BooleanSupplier cancelled); }
    private record QueryTask(long id, long generation, Work work,
        java.util.function.BiFunction<RepositoryService.Problem, String, Reply> failure, AtomicBoolean cancelled) {}
    private record QueryCompletion(QueryTask request, Reply result) {}
    private final Thread owner = Thread.currentThread();
    private final RepositoryService service;
    private final Runnable wakeup;
    private final Object mailbox = new Object();
    private final AtomicReference<Completion> completion = new AtomicReference<>();
    private final AtomicReference<QueryCompletion> comparisonCompletion = new AtomicReference<>();
    private final Thread worker;
    private volatile boolean closed;
    private Request pending, running, submitted;
    private QueryTask pendingComparison, runningComparison, submittedComparison;
    private Reply queryResult;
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
    /** Zero disables background polling, while discovery and explicit refresh remain available. */
    public void refreshSeconds(int seconds) {
        requireOwner();
        if (seconds < 0 || seconds > 120) throw new IllegalArgumentException("Git refresh interval");
        long interval = seconds * 1_000_000_000L;
        if (refreshInterval == interval) return;
        refreshInterval = interval; nextRefresh = completedAt + interval;
    }
    public void refresh() { requireOwner(); if (!closed && folder != null) requested = true; }
    /** Keep the visible snapshot while revoking any status that started before a write finished. */
    public void refreshAfterWrite() {
        requireOwner();
        if (closed || folder == null) return;
        synchronized (mailbox) {
            if (pending != null) pending.cancelled().set(true);
            if (running != null) running.cancelled().set(true);
            pending = null;
        }
        if (submitted != null) submitted.cancelled().set(true);
        submitted = null; completion.set(null); requested = true;
    }
    public Observation observation() { requireOwner(); return new Observation(folder, generation, submitted != null || requested, result, completedAt); }
    public long capabilities() {
        requireOwner(); String captured = folder;
        return submit((service, token) -> new CapabilitiesReply(service.capabilities(captured, token)),
            (problem, text) -> new CapabilitiesReply(new dev.tuink.project.git.RepositoryCapabilities.Failure(problem, text)), true);
    }
    public long compare(RepositoryComparison.Request request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new DiffReply(service.compare(request, token)),
            (problem, text) -> new DiffReply(new RepositoryComparison.Failure(problem, text)));
    }
    public long branches(RepositoryBranches.Request request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new BranchesReply(service.branches(request, token)),
            (problem, text) -> new BranchesReply(new RepositoryBranches.Failure(problem, text)));
    }
    public long compareBranches(RepositoryBranches.ComparisonRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new ChangesReply(service.compareBranches(request, token)),
            (problem, text) -> new ChangesReply(new RepositoryBranches.Failure(problem, text)));
    }
    public long compareBranchFile(RepositoryBranches.FileRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new BranchFileReply(service.compareBranchFile(request, token)),
            (problem, text) -> new BranchFileReply(new RepositoryBranches.Failure(problem, text)));
    }
    public long history(RepositoryHistory.PageRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new HistoryReply(service.history(request, token)),
            (problem, text) -> new HistoryReply(new RepositoryHistory.Failure(problem, text)));
    }
    /** Refresh the selected ref/current HEAD on the same worker, then pin its first history page. */
    public long openHistory(RepositoryHistory.Target previous) {
        requireOwner(); String captured = folder;
        return submit((service, token) -> {
            var status = service.status(captured, token);
            if (status instanceof RepositoryService.Cancelled || token.getAsBoolean()) return new HistoryReply(new RepositoryHistory.Cancelled());
            if (status instanceof RepositoryService.Failure failure) return new HistoryReply(new RepositoryHistory.Failure(failure.problem(), failure.message()));
            if (!(status instanceof RepositoryService.Ready ready)) return new HistoryReply(new RepositoryHistory.Failure(RepositoryService.Problem.ACCESS, "No Git repository in this folder"));
            var context = new RepositoryBranches.Request(ready.snapshot().location(), ready.snapshot().head());
            var result = service.branches(context, token);
            if (result instanceof RepositoryBranches.Cancelled || token.getAsBoolean()) return new HistoryReply(new RepositoryHistory.Cancelled());
            if (result instanceof RepositoryBranches.Failure failure) return new HistoryReply(new RepositoryHistory.Failure(failure.problem(), failure.message()));
            var catalog = ((RepositoryBranches.CatalogReady) result).catalog();
            var scope = previous == null ? RepositoryHistory.Scope.SELECTED : previous.scope();
            RepositoryBranches.Ref selected = null;
            if (previous != null && previous.branch() != null) {
                selected = catalog.refs().stream().filter(ref -> ref.fullName().equals(previous.branch().fullName())).findFirst().orElse(null);
                if (selected == null && scope == RepositoryHistory.Scope.SELECTED) return new HistoryReply(new RepositoryHistory.Failure(RepositoryService.Problem.CONTEXT_CHANGED,
                    catalog.truncated() ? "Selected branch is outside the limited catalog" : "Selected branch no longer exists"));
            }
            RepositoryBranches.Tag tag = null;
            if (previous != null && previous.tag() != null) {
                tag = catalog.tags().stream().filter(value -> value.fullName().equals(previous.tag().fullName())).findFirst().orElse(null);
                if (tag == null) return new HistoryReply(new RepositoryHistory.Failure(RepositoryService.Problem.CONTEXT_CHANGED, "Selected tag no longer exists"));
            }
            var target = RepositoryHistory.Target.captured(catalog, selected, tag, scope,
                previous == null ? RepositoryHistory.Order.TOPOLOGICAL : previous.order());
            return new HistoryReply(service.history(RepositoryHistory.PageRequest.first(target), token));
        }, (problem, text) -> new HistoryReply(new RepositoryHistory.Failure(problem, text)));
    }
    public long commitFiles(RepositoryHistory.CommitRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new CommitFilesReply(service.commitFiles(request, token)),
            (problem, text) -> new CommitFilesReply(new RepositoryHistory.Failure(problem, text)));
    }
    public long commitDiff(RepositoryHistory.FileRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new CommitDiffReply(service.commitDiff(request, token)),
            (problem, text) -> new CommitDiffReply(new RepositoryHistory.Failure(problem, text)));
    }
    public long deletedFile(RepositoryComparison.Request request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new DeletedFileReply(service.deletedFile(request, token)),
            (problem, text) -> new DeletedFileReply(new dev.tuink.project.git.RepositoryDeletedFile.Failure(problem, text)));
    }
    public long restoreDeletedFile(dev.tuink.project.git.RepositoryDeletedFile.Content content) {
        Objects.requireNonNull(content);
        return submit((service, token) -> new DeletedFileReply(service.restoreDeletedFile(content, token)),
            (problem, text) -> new DeletedFileReply(new dev.tuink.project.git.RepositoryDeletedFile.Failure(problem, text)));
    }
    public long historicalFile(RepositoryHistory.VersionRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new HistoricalFileReply(service.historicalFile(request, token)),
            (problem, text) -> new HistoricalFileReply(new RepositoryHistory.Failure(problem, text)));
    }
    public long fileHistory(RepositoryFileHistory.PageRequest request) {
        Objects.requireNonNull(request);
        return submit((service, token) -> new FileHistoryReply(service.fileHistory(request, token)),
            (problem, text) -> new FileHistoryReply(new RepositoryFileHistory.Failure(problem, text)));
    }
    private long submit(Work work, java.util.function.BiFunction<RepositoryService.Problem, String, Reply> failure) {
        return submit(work, failure, false);
    }
    private long submit(Work work, java.util.function.BiFunction<RepositoryService.Problem, String, Reply> failure, boolean unbound) {
        requireOwner(); cancelQuery();
        if (closed || !unbound && folder == null) return comparisonId;
        var task = new QueryTask(comparisonId, generation, work, failure, new AtomicBoolean());
        submittedComparison = task;
        synchronized (mailbox) { pendingComparison = task; mailbox.notifyAll(); }
        if (!workerStarted) { workerStarted = true; worker.start(); }
        return comparisonId;
    }
    public void cancelComparison() { cancelQuery(); }
    public void cancelQuery() {
        requireOwner(); comparisonId++; queryResult = null;
        synchronized (mailbox) {
            if (pendingComparison != null) pendingComparison.cancelled().set(true);
            if (runningComparison != null) runningComparison.cancelled().set(true);
            pendingComparison = null;
        }
        if (submittedComparison != null) submittedComparison.cancelled().set(true);
        submittedComparison = null; comparisonCompletion.set(null);
    }
    public ComparisonObservation comparison() {
        requireOwner(); return new ComparisonObservation(comparisonId, generation, submittedComparison != null, queryResult instanceof DiffReply reply ? reply.result() : null);
    }
    public QueryObservation query() {
        requireOwner(); return new QueryObservation(comparisonId, generation, submittedComparison != null, queryResult);
    }
    public boolean ready() { return completion.get() != null || comparisonCompletion.get() != null; }
    public boolean tick(long now, boolean visible) {
        requireOwner(); if (closed) return false;
        boolean changed = this.visible != visible; this.visible = visible;
        var comparison = comparisonCompletion.getAndSet(null);
        if (comparison != null && comparison.request() == submittedComparison && comparison.request().generation() == generation
            && !comparison.request().cancelled().get()) {
            submittedComparison = null; queryResult = comparison.result(); changed = true;
        }
        var finished = completion.getAndSet(null);
        if (finished != null && finished.request() == submitted && finished.request().generation() == generation
            && !finished.request().cancelled().get()) {
            submitted = null;
            result = finished.result();
            completedAt = now; nextRefresh = now + refreshInterval; changed = true;
        }
        if (folder != null && submitted == null && (requested || refreshInterval > 0 && visible && now - nextRefresh >= 0)) {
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
        return refreshInterval > 0 && visible ? Math.max(0, nextRefresh - now) : -1;
    }
    private void work() {
        while (!closed) {
            Request request; QueryTask comparison;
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
                Reply value;
                try { value = comparison.work().read(service, comparison.cancelled()::get); }
                catch (RuntimeException failure) { value = comparison.failure().apply(RepositoryService.Problem.COMMAND_FAILED, "Repository query failed"); }
                catch (OutOfMemoryError exhausted) { value = comparison.failure().apply(RepositoryService.Problem.OUTPUT_LIMIT, "Not enough memory to read Git data"); }
                synchronized (mailbox) {
                    runningComparison = null;
                    if (!closed && !comparison.cancelled().get()) comparisonCompletion.set(new QueryCompletion(comparison, value));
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
