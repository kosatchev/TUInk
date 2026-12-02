package dev.tuink.workbench.notes;

import dev.tuink.workbench.concurrent.SearchWorker;
import dev.tuink.workbench.concurrent.SearchCoordinator;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.notes.NotesSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Notes inventory/coverage adapter over the shared bounded search coordinator. */
public final class NotesSearchController implements AutoCloseable {
    public record State(String query, boolean caseSensitive, long generation, long resultGeneration, long membershipRevision,
                 boolean pending, boolean running, boolean stale, List<NotesSearch.Hit> hits,
                 List<NotesSearch.Issue> issues, NotesSearch.Progress progress, NotesSearch.Finished finished, String error,
                 SearchOptions options) {
        public State { hits = List.copyOf(hits); issues = List.copyOf(issues); }
        public State(String query, boolean caseSensitive, long generation, long resultGeneration, long membershipRevision,
              boolean pending, boolean running, boolean stale, List<NotesSearch.Hit> hits,
              List<NotesSearch.Issue> issues, NotesSearch.Progress progress, NotesSearch.Finished finished, String error) {
            this(query, caseSensitive, generation, resultGeneration, membershipRevision, pending, running, stale,
                hits, issues, progress, finished, error,
                new SearchOptions(!caseSensitive, SearchOptions.MatchMode.SUBSTRING, false));
        }
    }
    private final Thread owner = Thread.currentThread();
    private final SearchCoordinator<NotesSearch.Event, NotesSearch.Progress> execution;
    private int maximumMatches;
    private boolean automatic = true, active = true, resumeOnActivate;
    private final ArrayList<NotesSearch.Hit> hits = new ArrayList<>();
    private final ArrayList<NotesSearch.Issue> issues = new ArrayList<>();
    private List<NotesSearch.Hit> publishedHits = List.of();
    private List<NotesSearch.Issue> publishedIssues = List.of();
    private boolean hitsDirty, issuesDirty;
    private Object vaultIdentity;
    private List<NotesSearch.Source> inventory = List.of();
    private long membershipRevision;
    private String query = "", error;
    private SearchOptions options = SearchOptions.DEFAULT;
    private boolean stale, closed, dirty = true;
    private NotesSearch.Progress progress = new NotesSearch.Progress(0, 0, 0, 0);
    private NotesSearch.Finished finished;
    private boolean coverageFrozen, frozenRerun, frozenCurrentResults, frozenStale;
    private NotesSearch.Finished frozenFinished;
    private String frozenError;
    private State cached;

    public NotesSearchController(Runnable wakeup) { this(10_000, wakeup, null); }
    public NotesSearchController(int maximumMatches, Runnable wakeup) { this(maximumMatches, wakeup, null); }
    public NotesSearchController(int maximumMatches, Runnable wakeup, SearchWorker worker) {
        if (maximumMatches < 1 || maximumMatches > 100_000) throw new IllegalArgumentException("Invalid result limit");
        this.maximumMatches = maximumMatches;
        execution = new SearchCoordinator<>(worker, wakeup,
            event -> event instanceof NotesSearch.Progress next ? next : null,
            event -> event instanceof NotesSearch.Finished, this::accept,
            next -> { progress = next; dirty = true; }, () -> {
                error = "Search ended before completion; refresh results";
                finished = new NotesSearch.Finished(NotesSearch.Outcome.FAILED, progress.notes(), progress.matchingNotes(),
                    progress.matches(), progress.skipped(), error); dirty = true;
            });
    }
    public void preferences(boolean automatic, int maximumMatches) {
        requireOwner();
        if (maximumMatches < 1 || maximumMatches > 100_000) throw new IllegalArgumentException("Invalid result limit");
        boolean changed = this.automatic != automatic || this.maximumMatches != maximumMatches;
        this.automatic = automatic; this.maximumMatches = maximumMatches;
        if (changed && execution.pending()) { execution.revoke(); schedule(System.nanoTime(), false); }
    }
    public void active(boolean value, long now) {
        requireOwner(); if (active == value) return;
        if (!value) {
            resumeOnActivate = execution.pending() || execution.running() || execution.scheduled();
            if (resumeOnActivate) stop(false);
            else {
                boolean currentResults = execution.resultGeneration() == execution.generation();
                execution.revoke(); if (currentResults) execution.authorizeResults();
            }
        }
        active = value;
        if (value && resumeOnActivate) { resumeOnActivate = false; schedule(now, false); }
        dirty = true;
    }
    /** Identity includes the vault's open generation, even when reopening the same path. */
    public void inventory(Object vaultIdentity, long membershipRevision, List<NotesSearch.Source> sources, long now) {
        requireOwner(); this.inventory = List.copyOf(sources);
        boolean replacement = !Objects.equals(this.vaultIdentity, vaultIdentity);
        if (!replacement && this.membershipRevision == membershipRevision) return;
        this.vaultIdentity = vaultIdentity; this.membershipRevision = membershipRevision;
        boolean coverage = hasCoverage();
        if (replacement) discardFrozenCoverage(); else invalidateFrozenCoverage();
        execution.revoke();
        if (replacement) clearResults(); else { finished = null; stale = coverage; }
        schedule(now, false);
    }
    public void changed(String query, boolean caseSensitive, long now) {
        changed(query, new SearchOptions(!caseSensitive, SearchOptions.MatchMode.SUBSTRING, false), now);
    }
    public void changed(String query, SearchOptions options, long now) {
        requireOwner(); Objects.requireNonNull(query); Objects.requireNonNull(options);
        boolean coverage = hasCoverage(); invalidateFrozenCoverage(); execution.revoke();
        this.query = query; this.options = options; finished = null; stale = coverage;
        resumeOnActivate = false;
        if (query.isEmpty()) clearResults(); schedule(now, false);
    }
    public void request(long now) {
        requireOwner(); boolean coverage = hasCoverage(); invalidateFrozenCoverage(); execution.revoke();
        finished = null; stale = coverage; resumeOnActivate = false;
        if (query.isEmpty()) clearResults(); schedule(now, true);
    }
    public void stop() { stop(true); }
    private void stop(boolean explicit) {
        requireOwner(); discardFrozenCoverage(); execution.collect();
        boolean currentResults = execution.resultGeneration() == execution.generation();
        execution.revoke(); if (currentResults) execution.authorizeResults();
        long acceptedNotes = hits.stream().map(NotesSearch.Hit::id).distinct().count();
        progress = new NotesSearch.Progress(progress.notes(), acceptedNotes, hits.size(), progress.skipped());
        finished = new NotesSearch.Finished(NotesSearch.Outcome.CANCELLED, progress.notes(), acceptedNotes,
            hits.size(), progress.skipped(), explicit ? "" : "Search mode changed");
        if (explicit) resumeOnActivate = false;
        dirty = true;
    }
    public void freezeCoverage() {
        requireOwner(); if (closed || coverageFrozen) return;
        boolean coverage = hasCoverage(); coverageFrozen = true;
        frozenFinished = finished; frozenError = error; frozenStale = stale;
        frozenCurrentResults = execution.resultGeneration() == execution.generation();
        frozenRerun = execution.pending() || execution.running() || execution.scheduled();
        execution.revoke(); finished = null; error = null; stale = coverage && !query.isEmpty(); dirty = true;
    }
    public void resumeCoverage(long now) {
        requireOwner(); if (!coverageFrozen || closed) return;
        var terminal = frozenFinished; String terminalError = frozenError;
        boolean restore = terminal != null && !frozenRerun, authorize = frozenCurrentResults;
        boolean rerun = frozenRerun, terminalStale = frozenStale; discardFrozenCoverage();
        if (restore) {
            finished = terminal; error = terminalError; stale = terminalStale;
            if (authorize) execution.authorizeResults();
        } else if (rerun) schedule(now, false);
        dirty = true;
    }
    private boolean hasCoverage() {
        return finished != null || execution.running() || !hits.isEmpty()
            || coverageFrozen && (frozenFinished != null || frozenRerun);
    }
    private void invalidateFrozenCoverage() { frozenFinished = null; frozenError = null; frozenCurrentResults = false; }
    private void discardFrozenCoverage() {
        coverageFrozen = false; frozenRerun = false; frozenStale = false; invalidateFrozenCoverage();
    }
    private void schedule(long now, boolean immediate) {
        error = null;
        boolean requested = !closed && active && vaultIdentity != null && !query.isEmpty();
        if (coverageFrozen) frozenRerun = requested && (immediate || automatic);
        execution.schedule(now, immediate, automatic, requested && !coverageFrozen); dirty = true;
    }
    private void clearResults() {
        hits.clear(); issues.clear(); progress = new NotesSearch.Progress(0, 0, 0, 0);
        publishedHits = List.of(); publishedIssues = List.of(); hitsDirty = false; issuesDirty = false;
        finished = null; error = null; stale = false; execution.clearResults(); dirty = true;
    }
    public boolean collect(long now) {
        requireOwner(); boolean changed = execution.collect();
        if (!closed && !coverageFrozen && active && execution.ready(now)) {
            try {
                var request = new NotesSearch.Request(query, options, maximumMatches);
                List<NotesSearch.Source> sources = inventory;
                clearResults(); execution.start((cancelled, events) -> NotesSearch.run(request, sources, cancelled, events::accept));
            } catch (RuntimeException failure) {
                execution.revoke(); error = Objects.toString(failure.getMessage(), "Cannot start notes search");
            }
            changed = true;
        }
        dirty |= changed; return changed;
    }
    private void accept(NotesSearch.Event event) {
        if (event instanceof NotesSearch.Matches batch) { hits.addAll(batch.hits()); hitsDirty = true; }
        else if (event instanceof NotesSearch.Issue issue) { issues.add(issue); issuesDirty = true; }
        else if (event instanceof NotesSearch.Finished result) {
            finished = result;
            progress = new NotesSearch.Progress(result.notes(), result.matchingNotes(), result.matches(), result.skipped());
            if (result.outcome() == NotesSearch.Outcome.FAILED) error = result.reason();
        }
        dirty = true;
    }
    public State state() {
        requireOwner();
        if (dirty) {
            if (hitsDirty) { publishedHits = List.copyOf(hits); hitsDirty = false; }
            if (issuesDirty) { publishedIssues = List.copyOf(issues); issuesDirty = false; }
            cached = new State(query, !options.caseInsensitive(), execution.generation(), execution.resultGeneration(),
                membershipRevision, execution.pending(), execution.running(), stale, publishedHits, publishedIssues, progress, finished, error, options);
            dirty = false;
        }
        return cached;
    }
    public long generation() { requireOwner(); return execution.generation(); }
    public long nanosUntilWakeup(long now) { requireOwner(); return execution.nanosUntilWakeup(now); }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("Notes search owner thread required"); }
    @Override public void close() { requireOwner(); closed = true; discardFrozenCoverage(); execution.close(); }
}
