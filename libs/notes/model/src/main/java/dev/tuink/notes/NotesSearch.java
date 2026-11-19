package dev.tuink.notes;

import dev.tuink.core.SearchLimitException;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.project.search.ProjectSearch;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Notes' typed projections and compatibility events over the shared, bounded search engine. */
public final class NotesSearch {
    public static final int MAX_QUERY_LENGTH = ProjectSearch.MAX_QUERY_LENGTH;
    public static final int MAX_LINE_LENGTH = ProjectSearch.MAX_LINE_LENGTH;
    public static final long RESULT_MEMORY_LIMIT = ProjectSearch.RESULT_MEMORY_LIMIT;
    private NotesSearch() {}

    public record Request(String query, SearchOptions options, int maximumMatches) {
        public Request(String query, boolean caseSensitive, int maximumMatches) {
            this(query, new SearchOptions(!caseSensitive, SearchOptions.MatchMode.SUBSTRING, false), maximumMatches);
        }
        public Request { new ProjectSearch.Request(query, options, maximumMatches); }
        public boolean caseSensitive() { return !options.caseInsensitive(); }
    }
    @FunctionalInterface public interface Control { void checkpoint(); }
    public interface Source {
        String id();
        /** Returns one completely read, immutable note and its confirmed version. */
        Input read(Control control) throws IOException;
    }
    public record Input(NoteDocument document, Object version) {
        public Input { Objects.requireNonNull(document, "document"); Objects.requireNonNull(version, "version"); }
    }
    public enum Kind { TITLE, BODY }
    /** BODY addresses full raw UTF-16; TITLE addresses the decoded title. A legacy unknown lineStart is -1. */
    public record Hit(String id, Object version, Kind kind, int start, int end,
                      String snippet, int snippetOffset, int bodyStart, int lineStart) {
        public Hit(String id, Object version, Kind kind, int start, int end, String snippet, int snippetOffset, int bodyStart) {
            this(id, version, kind, start, end, snippet, snippetOffset, bodyStart, -1);
        }
        public Hit {
            Objects.requireNonNull(id); Objects.requireNonNull(version); Objects.requireNonNull(kind); Objects.requireNonNull(snippet);
            if (start < 0 || end < start || snippetOffset < 0 || bodyStart < 0 || lineStart < -1 || lineStart > start)
                throw new IllegalArgumentException("Invalid note search range");
        }
    }
    public enum Outcome { COMPLETE, PARTIAL, LIMIT, CANCELLED, FAILED }
    public sealed interface Event permits Matches, Progress, Issue, Finished {}
    public record Matches(List<Hit> hits) implements Event {
        public Matches { hits = List.copyOf(hits); }
    }
    public record Progress(long notes, long matchingNotes, long matches, long skipped) implements Event {}
    public record Issue(String id, String reason) implements Event {}
    public record Finished(Outcome outcome, long notes, long matchingNotes, long matches, long skipped,
                           String reason) implements Event {}
    @FunctionalInterface public interface Events { void accept(Event event); }

    /** Shared source inventory: one confirmed read per distinct note, then TITLE and raw BODY projections. */
    public static ProjectSearch.Sources sources(List<Source> sources) {
        List<Source> captured = List.copyOf(sources);
        return (control, visitor) -> {
            Set<String> seen = new HashSet<>();
            for (Source source : captured) {
                control.checkpoint();
                String id = Objects.requireNonNull(source.id(), "note id");
                if (seen.add(id)) visitor.accept(source(id, source));
            }
        };
    }

    private static ProjectSearch.Source source(String id, Source source) {
        return new ProjectSearch.Source() {
            @Override public String key() { return id; }
            @Override public String label() { return id; }
            @Override public DocumentResource resource() { return null; }
            @Override public ProjectSearch.ReadVersion readProjections(ProjectSearch.Control control, ProjectSearch.Projections projections) throws IOException {
                Input input;
                try { input = Objects.requireNonNull(source.read(control::checkpoint), "note input"); }
                catch (CancellationException | SearchLimitException stop) { throw stop; }
                catch (RuntimeException failure) { throw new IOException(Objects.toString(failure.getMessage(), "Cannot read note"), failure); }
                control.checkpoint();
                NoteDocument document = input.document();
                String title = document.effectiveTitle();
                projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.TITLE,
                    title, 0, title.length(), document.bodyStart()));
                projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.BODY,
                    document.raw(), document.bodyStart(), document.raw().length(), document.bodyStart()));
                control.checkpoint();
                return new ProjectSearch.ReadVersion(null, DocumentOpenMode.DETECT, input.version());
            }
        };
    }

    public static ProjectSearch.Match commonMatch(Hit hit) {
        Objects.requireNonNull(hit);
        var target = new ProjectSearch.Target(hit.id(), hit.id(), null, null, -1,
            new ProjectSearch.ReadVersion(null, DocumentOpenMode.DETECT, hit.version()));
        return new ProjectSearch.Match(target, new ProjectSearch.ProjectionRange(
            hit.kind() == Kind.TITLE ? ProjectSearch.ProjectionKind.TITLE : ProjectSearch.ProjectionKind.BODY,
            hit.start(), hit.end(), hit.bodyStart(), hit.lineStart()), hit.snippet(), hit.snippetOffset());
    }

    public static Hit hit(ProjectSearch.Match match) {
        Objects.requireNonNull(match);
        if (!(match.range() instanceof ProjectSearch.ProjectionRange range))
            throw new IllegalArgumentException("A note hit must retain its TITLE or BODY projection");
        return new Hit(match.target().key(), match.target().readVersion().token(),
            range.kind() == ProjectSearch.ProjectionKind.TITLE ? Kind.TITLE : Kind.BODY,
            range.start(), range.end(), match.snippet(), match.snippetOffset(), range.bodyStart(), range.lineStart());
    }

    public static void run(Request request, List<Source> sources, BooleanSupplier cancelled, Events events) {
        Objects.requireNonNull(request); Objects.requireNonNull(cancelled); Objects.requireNonNull(events);
        var adapter = new EventAdapter(events);
        ProjectSearch.run(new ProjectSearch.Request(request.query(), request.options(), request.maximumMatches()),
            sources(sources), cancelled, adapter::accept);
        // The general engine intentionally publishes no terminal event for a revoked run.
        // Preserve Notes' old synchronous API without adding a second execution or scanning loop.
        if (!adapter.finished) adapter.finish(Outcome.CANCELLED, "");
    }

    private static final class EventAdapter {
        final Events events;
        final Set<String> matching = new HashSet<>();
        long notes, matches, skipped;
        boolean finished;
        EventAdapter(Events events) { this.events = events; }
        void accept(ProjectSearch.Event event) {
            if (event instanceof ProjectSearch.Matches batch) {
                List<Hit> hits = batch.matches().stream().map(NotesSearch::hit).toList();
                events.accept(new Matches(hits));
                for (Hit hit : hits) matching.add(hit.id());
                matches += hits.size();
            } else if (event instanceof ProjectSearch.Issue issue) {
                events.accept(new Issue(issue.label(), issue.reason()));
            } else if (event instanceof ProjectSearch.Progress progress) {
                notes = progress.files() + progress.skipped(); skipped = progress.skipped();
                events.accept(new Progress(notes, matching.size(), matches, skipped));
            } else if (event instanceof ProjectSearch.Finished terminal) {
                notes = terminal.files() + terminal.skipped(); skipped = terminal.skipped();
                finish(Outcome.valueOf(terminal.outcome().name()), terminal.reason());
            }
        }
        void finish(Outcome outcome, String reason) {
            finished = true;
            try { events.accept(new Finished(outcome, notes, matching.size(), matches, skipped, reason)); }
            catch (CancellationException revoked) { /* The coordinator already retired the event's generation. */ }
        }
    }
}
