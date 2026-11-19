package dev.tuink.project.search;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProjectSearchProjectionTest {
    private record Query(String text, SearchOptions options, List<String> expected) {}

    @Test void fileLinesAndTypedProjectionsShareOptionsSnippetsAndLogicalLineSemantics() {
        List<String> lines = List.of("🙂 needle needles NEEDLE", "Σ σ ς", "");
        String raw = "ignored metadata\r\n" + String.join("\r\n", lines);
        int body = raw.indexOf("🙂");
        List<Query> queries = List.of(
            new Query("needle", new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING, true), List.of("needle", "NEEDLE")),
            new Query("nee?le", new SearchOptions(true, SearchOptions.MatchMode.WILDCARD, true), List.of("needle", "NEEDLE")),
            new Query("n(?:ee)dle", new SearchOptions(true, SearchOptions.MatchMode.REGEX, true), List.of("needle", "NEEDLE")),
            new Query("needle", new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, true), List.of("needle")),
            new Query("Σ", new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING, true), List.of("Σ", "σ", "ς")),
            new Query("^$", new SearchOptions(false, SearchOptions.MatchMode.REGEX, false), List.of("")));
        Object version = new Object();
        for (Query query : queries) {
            var file = ProjectSearch.snapshot("file", "file", null,
                new DocumentSnapshot(new DocumentId("file"), 7, lines), DocumentOpenMode.UTF_8);
            var projection = projected("note", (control, segments) -> {
                segments.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.BODY, raw, body, raw.length(), body));
                return new ProjectSearch.ReadVersion(null, DocumentOpenMode.UTF_8, version);
            });
            List<ProjectSearch.Match> ordinary = matches(run(query, file));
            List<ProjectSearch.Match> typed = matches(run(query, projection));
            assertEquals(query.expected(), ordinary.stream().map(hit -> lines.get(hit.line()).substring(hit.start(), hit.end())).toList(), query.text());
            assertEquals(query.expected(), typed.stream().map(hit -> raw.substring(hit.start(), hit.end())).toList(), query.text());
            assertEquals(ordinary.stream().map(ProjectSearch.Match::snippet).toList(), typed.stream().map(ProjectSearch.Match::snippet).toList());
            for (int i = 0; i < typed.size(); i++) {
                var hit = typed.get(i);
                var range = assertInstanceOf(ProjectSearch.ProjectionRange.class, hit.range());
                assertSame(version, hit.target().readVersion().token());
                assertEquals(body, range.bodyStart());
                assertThrows(IllegalStateException.class, hit::line);
                assertEquals(ordinary.get(i).start() - ordinary.get(i).snippetOffset(), hit.start() - hit.snippetOffset());
                assertEquals(raw.substring(hit.start(), hit.end()),
                    hit.snippet().substring(hit.start() - hit.snippetOffset(), hit.end() - hit.snippetOffset()));
            }
        }
    }

    @Test void titleAndBodyShareOneVersionAndHaveDistinctNonFabricatedLineKeys() {
        Object version = new Object();
        String raw = "---\r\n---\r\nneedle needle\r\nneedle";
        int body = raw.indexOf("needle");
        var source = projected("note", (control, projections) -> {
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.TITLE, "needle needle", 0, 13, body));
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.BODY, raw, body, raw.length(), body));
            return new ProjectSearch.ReadVersion(null, DocumentOpenMode.DETECT, version);
        });
        List<ProjectSearch.Match> hits = matches(run(new Query("needle", SearchOptions.DEFAULT, List.of()), source));
        assertEquals(5, hits.size());
        assertSame(hits.get(0).target(), hits.get(4).target());
        assertEquals(hits.get(0).lineKey(), hits.get(1).lineKey());
        assertEquals(hits.get(2).lineKey(), hits.get(3).lineKey());
        assertNotEquals(hits.get(0).lineKey(), hits.get(2).lineKey());
        assertNotEquals(hits.get(2).lineKey(), hits.get(4).lineKey());
        assertEquals(new ProjectSearch.LineKey(ProjectSearch.ProjectionKind.BODY, raw.lastIndexOf("needle")), hits.get(4).lineKey());
    }

    @Test void aLimitStillConfirmsTheWholeSourceBeforeAnyBatchCanEscape() {
        var confirmed = new AtomicBoolean();
        var traversed = new AtomicInteger();
        var source = projected("note", (control, projections) -> {
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.TITLE, "needle ".repeat(300), 0, 2100, 20));
            traversed.incrementAndGet();
            assertFalse(confirmed.get());
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.BODY, "needle", 0, 6, 0));
            confirmed.set(true);
            return new ProjectSearch.ReadVersion(null, DocumentOpenMode.DETECT, "confirmed");
        });
        var events = new ArrayList<ProjectSearch.Event>();
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 200),
            (control, visitor) -> visitor.accept(source), () -> false, event -> {
                if (event instanceof ProjectSearch.Matches) assertTrue(confirmed.get(), "a complete source receipt precedes every batch");
                events.add(event);
            });
        assertEquals(1, traversed.get());
        assertEquals(200, matches(events).size());
        assertEquals(2, events.stream().filter(ProjectSearch.Matches.class::isInstance).count());
        assertEquals(ProjectSearch.Outcome.LIMIT, ((ProjectSearch.Finished) events.getLast()).outcome());
    }

    @Test void aFailedReceiptDiscardsAllTypedProjectionsEvenAfterTheResultLimitWasReached() {
        var completedRead = new AtomicBoolean();
        var bad = projected("bad", (control, projections) -> {
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.TITLE, "needle ".repeat(300), 0, 2100, 0));
            completedRead.set(true);
            throw new IOException("Version changed after decoding");
        });
        var good = ProjectSearch.snapshot("good", "good", null,
            new DocumentSnapshot(new DocumentId("good"), 1, List.of("needle")), DocumentOpenMode.UTF_8);
        var events = new ArrayList<ProjectSearch.Event>();
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 1), (control, visitor) -> {
            visitor.accept(bad); visitor.accept(good);
        }, () -> false, events::add);
        assertTrue(completedRead.get());
        assertEquals(List.of("good"), matches(events).stream().map(hit -> hit.target().key()).toList());
        var finished = (ProjectSearch.Finished) events.getLast();
        assertEquals(ProjectSearch.Outcome.PARTIAL, finished.outcome());
        assertEquals(1, finished.skipped());
    }

    @Test void cancellationDuringAProjectionDoesNotPublishAnUnconfirmedPrefix() {
        var cancelled = new AtomicBoolean();
        var visits = new AtomicInteger();
        CharSequence text = new CharSequence() {
            public int length() { return 10_000; }
            public char charAt(int index) { if (visits.incrementAndGet() == 300) cancelled.set(true); return 'a'; }
            public CharSequence subSequence(int first, int last) { return "a".repeat(last - first); }
        };
        var source = projected("cancelled", (control, projections) -> {
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.TITLE, "needle", 0, 6, 0));
            projections.accept(new ProjectSearch.TextProjection(ProjectSearch.ProjectionKind.BODY, text, 0, text.length(), 0));
            fail("Cancelled projection must not confirm a version");
            return null;
        });
        var events = new ArrayList<ProjectSearch.Event>();
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 100),
            (control, visitor) -> visitor.accept(source), cancelled::get, events::add);
        assertTrue(visits.get() >= 300 && visits.get() < text.length());
        assertTrue(events.isEmpty(), "superseded input keeps the existing no-terminal/no-match contract");
    }

    private interface Read { ProjectSearch.ReadVersion read(ProjectSearch.Control control, ProjectSearch.Projections projections) throws IOException; }
    private static ProjectSearch.Source projected(String id, Read read) {
        return new ProjectSearch.Source() {
            public String key() { return id; }
            public String label() { return id; }
            public DocumentResource resource() { return null; }
            public ProjectSearch.ReadVersion readProjections(ProjectSearch.Control control, ProjectSearch.Projections projections) throws IOException {
                return read.read(control, projections);
            }
        };
    }
    private static List<ProjectSearch.Event> run(Query query, ProjectSearch.Source source) {
        var events = new ArrayList<ProjectSearch.Event>();
        ProjectSearch.run(new ProjectSearch.Request(query.text(), query.options(), 100),
            (control, visitor) -> visitor.accept(source), () -> false, events::add);
        assertEquals(ProjectSearch.Outcome.COMPLETE, ((ProjectSearch.Finished) events.getLast()).outcome());
        return events;
    }
    private static List<ProjectSearch.Match> matches(List<ProjectSearch.Event> events) {
        return events.stream().filter(ProjectSearch.Matches.class::isInstance).map(ProjectSearch.Matches.class::cast)
            .flatMap(batch -> batch.matches().stream()).toList();
    }
}
