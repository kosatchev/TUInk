package dev.tuink.workbench.jvm.search;

import dev.tuink.workbench.concurrent.SearchWorker;
import dev.tuink.workbench.concurrent.SearchCoordinator;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceId;
import dev.tuink.project.search.ProjectSearch;
import dev.tuink.project.search.SearchPreferences;
import dev.tuink.project.search.jvm.JvmSearchSources;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** Owner-thread search state and bounded worker protocol, independent of controls, focus and rendering. */
public final class ProjectSearchController implements AutoCloseable {
    public interface Project { Path root(); long generation(); }
    public record Input(String query, SearchOptions options, SearchPreferences preferences, String includes, String excludes,
                 boolean respectIgnore, boolean hidden, DocumentOpenMode encoding, Path scope) {
        public Input {
            Objects.requireNonNull(query); Objects.requireNonNull(options); Objects.requireNonNull(preferences);
            Objects.requireNonNull(includes); Objects.requireNonNull(excludes); Objects.requireNonNull(encoding);
        }
    }
    /** Batches retain accepted events; observations never repeatedly flatten/copy every match. */
    public record Observation(long resultEpoch, long scopeResetGeneration, long resultGeneration, boolean running, boolean pending,
                       boolean dirty, boolean stale, long scanned, long skipped, ProjectSearch.Finished finished, String error,
                       List<ProjectSearch.Matches> batches, List<ProjectSearch.Issue> issues, Set<String> staleGroups) {
        public Observation { batches = List.copyOf(batches); issues = List.copyOf(issues); staleGroups = Set.copyOf(staleGroups); }
    }
    public interface Port {
        Input input();
        void adopt(Observation observation);
        /** Captured on the owner; the returned function must be detached and safe on a worker. */
        Function<Path, String> labels(Path root);
    }

    private final Thread owner = Thread.currentThread();
    private final Project project;
    private final Port port;
    private final SearchCoordinator<ProjectSearch.Event, ProjectSearch.Progress> execution;
    private boolean active = true, resumeOnActivate;
    private final ArrayList<ProjectSearch.Matches> batches = new ArrayList<>();
    private final ArrayList<ProjectSearch.Issue> issues = new ArrayList<>();
    private final Map<String, ProjectSearch.Target> targets = new LinkedHashMap<>();
    private final Set<String> staleGroups = new HashSet<>();
    private long projectGeneration;
    private long resultEpoch, scopeResetGeneration, scanned, skipped;
    private int matches;
    private boolean closed, dirty, stale, observationDirty = true;
    private ProjectSearch.Finished finished;
    private String error;
    private Observation cached;
    private Map<DocumentId, Long> captured = Map.of();
    private Map<DocumentId, ResourceId> capturedNames = Map.of();
    private final Set<DocumentId> searchedBuffers = new HashSet<>();
    public ProjectSearchController(Project project, Port port, Runnable wakeup) { this(project, port, wakeup, null); }
    public ProjectSearchController(Project project, Port port, Runnable wakeup, SearchWorker worker) {
        this.project = Objects.requireNonNull(project); this.port = Objects.requireNonNull(port);
        execution = new SearchCoordinator<>(worker, wakeup,
            event -> event instanceof ProjectSearch.Progress progress ? progress : null,
            event -> event instanceof ProjectSearch.Finished, this::accept, this::accept, () -> {
                error = "Search ended before completion; refresh results"; observationDirty = true;
            });
        projectGeneration = project.generation(); publish();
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
        if (value && resumeOnActivate) { resumeOnActivate = false; changed(now); }
        observationDirty = true; publish();
    }
    public void changed(long now) {
        requireOwner(); synchronizeProject(); execution.revoke();
        Input input = port.input(); stale = !targets.isEmpty();
        execution.schedule(now, false, input.preferences().automatic(), active && !input.query().isEmpty());
        error = null; finished = null; dirty = true; resumeOnActivate = false; observationDirty = true;
        if (input.query().isEmpty()) { clearResults(); captured = Map.of(); capturedNames = Map.of(); searchedBuffers.clear(); }
        publish();
    }
    public void request() {
        requireOwner(); synchronizeProject();
        if (port.input().query().isEmpty()) { reset(); return; }
        execution.revoke(); error = null; dirty = true; finished = null; resumeOnActivate = false; observationDirty = true;
        execution.schedule(System.nanoTime(), true, true, active); publish();
    }
    public void preferencesChanged(long now) {
        requireOwner();
        if (!execution.pending()) return;
        execution.revoke();
        var input = port.input();
        execution.schedule(now, false, input.preferences().automatic(), active && !input.query().isEmpty());
        observationDirty = true; publish();
    }
    public void markStale() {
        requireOwner(); if (!stale) { stale = true; observationDirty = true; publish(); }
    }
    public void reset() {
        requireOwner(); execution.revoke(); projectGeneration = project.generation();
        resumeOnActivate = false; captured = Map.of(); capturedNames = Map.of(); searchedBuffers.clear(); clearResults(); publish();
    }
    private boolean synchronizeProject() {
        if (projectGeneration == project.generation()) return false;
        // A reopened spelling revokes progress, replies and navigation before collection.
        scopeResetGeneration++; reset(); return true;
    }
    public void stop() { stop(true); }
    private void stop(boolean explicit) {
        requireOwner(); collect();
        boolean currentResults = execution.resultGeneration() == execution.generation();
        execution.revoke();
        finished = new ProjectSearch.Finished(ProjectSearch.Outcome.CANCELLED, scanned, matches, skipped,
            explicit ? "" : "Search mode changed");
        if (currentResults) execution.authorizeResults();
        if (explicit) resumeOnActivate = false;
        dirty = false; observationDirty = true; publish();
    }
    private void clearResults() {
        resultEpoch++; batches.clear(); issues.clear(); targets.clear(); staleGroups.clear(); matches = 0;
        finished = null; error = null; stale = false; scanned = 0; skipped = 0; dirty = false;
        execution.clearResults(); observationDirty = true;
    }
    public boolean tick(Supplier<List<JvmSearchSources.Buffer>> buffers, Map<DocumentId, Long> revisions,
                 Map<DocumentId, ResourceId> names, long now) {
        requireOwner(); boolean changed = collect();
        for (var entry : captured.entrySet()) {
            if (!searchedBuffers.contains(entry.getKey())) continue;
            Long current = revisions.get(entry.getKey());
            boolean renamed = !Objects.equals(names.get(entry.getKey()), capturedNames.get(entry.getKey()));
            if (current == null || !current.equals(entry.getValue()) || renamed) {
                boolean wasStale = stale;
                for (var target : targets.values()) if (entry.getKey().equals(target.documentId())
                    && (target.revision() != (current == null ? -1 : current) || renamed))
                    observationDirty |= staleGroups.add(target.key());
                // A searched buffer with no old matches can also invalidate coverage.
                stale = true; observationDirty |= !wasStale; changed |= !wasStale;
            }
        }
        if (!closed && active && execution.ready(now)) {
            Path root = project.root();
            if (root == null) { execution.revoke(); error = "Open a folder to search"; observationDirty = true; publish(); return true; }
            try {
                Input input = port.input();
                var request = new ProjectSearch.Request(input.query(), input.options(), input.preferences().maximumMatches());
                List<JvmSearchSources.Buffer> capturedBuffers = buffers.get();
                HashMap<DocumentId, Long> next = new HashMap<>();
                HashMap<DocumentId, ResourceId> nextNames = new HashMap<>();
                for (var buffer : capturedBuffers) {
                    next.put(buffer.snapshot().documentId(), buffer.snapshot().revision());
                    nextNames.put(buffer.snapshot().documentId(), buffer.binding().resource().id());
                }
                captured = Map.copyOf(next); capturedNames = Map.copyOf(nextNames); searchedBuffers.clear();
                var options = new JvmSearchSources.Options(input.includes(), input.excludes(), input.respectIgnore(),
                    input.hidden(), input.encoding(), input.preferences().maximumFileMiB());
                var sources = new JvmSearchSources(root, input.scope() == null ? root : input.scope(), options, capturedBuffers, port.labels(root));
                clearResults();
                execution.start((cancelled, events) -> ProjectSearch.run(request, sources, cancelled, events::accept));
            } catch (RuntimeException failure) { execution.revoke(); error = failure.getMessage(); observationDirty = true; }
            catch (OutOfMemoryError exhausted) { execution.revoke(); error = "Not enough memory to capture search inputs"; observationDirty = true; }
            publish(); return true;
        }
        publish(); return changed;
    }
    private boolean collect() {
        boolean changed = synchronizeProject();
        changed |= execution.collect(); observationDirty |= changed; return changed;
    }
    private void accept(ProjectSearch.Event event) {
        if (event instanceof ProjectSearch.BufferSearched buffer) searchedBuffers.add(buffer.documentId());
        else if (event instanceof ProjectSearch.Matches batch) {
            batches.add(batch); matches += batch.matches().size();
            for (var match : batch.matches()) targets.putIfAbsent(match.target().key(), match.target());
        } else if (event instanceof ProjectSearch.Progress progress) {
            scanned = progress.files(); skipped = progress.skipped();
        } else if (event instanceof ProjectSearch.Issue issue) issues.add(issue);
        else if (event instanceof ProjectSearch.Finished result) {
            finished = result; scanned = result.files(); skipped = result.skipped(); dirty = false;
            if (result.outcome() == ProjectSearch.Outcome.FAILED) error = result.reason();
        }
        observationDirty = true;
    }
    public Observation observation() {
        requireOwner(); synchronizeProject();
        if (observationDirty) {
            cached = new Observation(resultEpoch, scopeResetGeneration, execution.resultGeneration(), execution.running(), execution.pending(), dirty, stale,
                scanned, skipped, finished, error, batches, issues, staleGroups);
            observationDirty = false;
        }
        return cached;
    }
    private void publish() { if (observationDirty) port.adopt(observation()); }
    public long nanosUntilWakeup(long now) { requireOwner(); synchronizeProject(); return execution.nanosUntilWakeup(now); }
    public long generation() { requireOwner(); synchronizeProject(); return execution.generation(); }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("Search owner thread required"); }
    @Override public void close() { requireOwner(); closed = true; execution.close(); observationDirty = true; publish(); }
}
