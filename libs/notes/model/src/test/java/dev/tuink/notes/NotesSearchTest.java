package dev.tuink.notes;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.search.SearchOptions;
import dev.tuink.project.search.ProjectSearch;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NotesSearchTest {
    @Test void titleProjectionAndRawBodyUseTheSharedUnicodeMatcherAndTheirOwnCoordinates() {
        String raw = "---\ntitle: '🙂 NEEDLE'\ncustom: needle\nattachments: [needle.png]\n---\n"
            + "first\r\n🙂 needle\r\n```html\r\n<b>NEEDLE</b>\r\n```\r\n";
        NoteDocument document = NoteDocument.parse(raw, "filename.md");
        Object version = new Object();
        Result result = search("needle", false, 100, List.of(source("note", document, version)));
        assertEquals(NotesSearch.Outcome.COMPLETE, result.finished().outcome());
        assertEquals(1, result.finished().matchingNotes());
        assertEquals(3, result.finished().matches());
        assertEquals(NotesSearch.Kind.TITLE, result.hits().get(0).kind());
        assertEquals(3, result.hits().get(0).start());
        for (NotesSearch.Hit hit : result.hits()) {
            assertSame(version, hit.version());
            assertEquals(document.bodyStart(), hit.bodyStart());
            String searched = hit.kind() == NotesSearch.Kind.TITLE ? document.effectiveTitle() : raw;
            assertEquals("needle", searched.substring(hit.start(), hit.end()).toLowerCase(java.util.Locale.ROOT));
            assertEquals(searched.substring(hit.start(), hit.end()),
                hit.snippet().substring(hit.start() - hit.snippetOffset(), hit.end() - hit.snippetOffset()));
            if (hit.kind() == NotesSearch.Kind.BODY) assertTrue(hit.start() >= document.bodyStart());
        }
    }

    @Test void literalQueryDoesNotBecomeRegexAndCaseSensitiveIsIndependent() {
        NoteDocument document = NoteDocument.parse("a.b axb A.B", "plain.md");
        Result insensitive = search("a.b", false, 100, List.of(source("note", document, "v")));
        assertEquals(List.of(0, 8), insensitive.hits().stream().map(NotesSearch.Hit::start).toList());
        Result sensitive = search("a.b", true, 100, List.of(source("note", document, "v")));
        assertEquals(1, sensitive.hits().size());
        assertEquals(0, sensitive.hits().get(0).start());
    }

    @Test void filenameOnlyTitleHitHasNoFakeRawRangeAndCanTargetAnEmptyBody() {
        NoteDocument document = NoteDocument.parse("", "Filename.md");
        Result result = search("name", false, 100, List.of(source("id", document, "version")));
        NotesSearch.Hit hit = result.hits().get(0);
        assertEquals(NotesSearch.Kind.TITLE, hit.kind());
        assertEquals(4, hit.start());
        assertEquals(8, hit.end());
        assertEquals(0, hit.bodyStart());
        assertEquals(1, result.finished().matchingNotes());
    }

    @Test void readFailuresAndLongLinesArePartialAndDoNotHideLaterNotes() {
        var failed = new NotesSearch.Source() {
            public String id() { return "failed"; }
            public NotesSearch.Input read(NotesSearch.Control control) throws IOException { throw new IOException("gone"); }
        };
        Result result = search("needle", false, 100, List.of(failed,
            source("long", NoteDocument.parse("x".repeat(NotesSearch.MAX_LINE_LENGTH + 1), "long.md"), "v1"),
            source("good", NoteDocument.parse("needle", "good.md"), "v2")));
        assertEquals(NotesSearch.Outcome.PARTIAL, result.finished().outcome());
        assertEquals(3, result.finished().notes());
        assertEquals(2, result.finished().skipped());
        assertEquals(List.of("good"), result.hits().stream().map(NotesSearch.Hit::id).toList());
        assertEquals(2, result.issues().size());
    }

    @Test void resultCountAndRetainedSnippetBudgetHaveExplicitLimitOutcomes() {
        NoteDocument document = NoteDocument.parse("a a a a a", "plain.md");
        Result count = search("a", true, 2, List.of(source("id", document, "v")));
        assertEquals(NotesSearch.Outcome.LIMIT, count.finished().outcome());
        assertEquals(2, count.hits().size());

        String longIdentity = "id".repeat(50_000);
        Result memory = search("a", true, 1000,
            List.of(source(longIdentity, NoteDocument.parse("a ".repeat(100), "plain.md"), "v")));
        assertEquals(NotesSearch.Outcome.LIMIT, memory.finished().outcome());
        assertTrue(memory.hits().size() > 0 && memory.hits().size() < 100);
        long retained = memory.hits().stream().mapToLong(hit -> 224L + 2L * (hit.snippet().length() + hit.id().length())).sum();
        assertTrue(retained <= NotesSearch.RESULT_MEMORY_LIMIT);
    }

    @Test void cancellationPreservesAnExplicitPartialPrefixAndDoesNotReadAnotherSource() {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicInteger laterReads = new AtomicInteger();
        var events = new ArrayList<NotesSearch.Event>();
        NotesSearch.Source later = new NotesSearch.Source() {
            public String id() { return "later"; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                laterReads.incrementAndGet(); return new NotesSearch.Input(NoteDocument.parse("needle", "later.md"), "v2");
            }
        };
        NotesSearch.run(new NotesSearch.Request("needle", false, 100),
            List.of(source("first", NoteDocument.parse("needle", "first.md"), "v1"), later), cancelled::get, event -> {
                events.add(event);
                if (event instanceof NotesSearch.Progress) cancelled.set(true);
            });
        Result result = result(events);
        assertEquals(NotesSearch.Outcome.CANCELLED, result.finished().outcome());
        assertEquals(1, result.hits().size());
        assertEquals(0, laterReads.get());
    }

    @Test void duplicateNoteIdentitiesProduceOneGroupAndOnlyOneRead() {
        AtomicInteger reads = new AtomicInteger();
        var source = new NotesSearch.Source() {
            public String id() { return "same"; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                reads.incrementAndGet(); return new NotesSearch.Input(NoteDocument.parse("needle needle", "plain.md"), "v");
            }
        };
        Result result = search("needle", false, 100, List.of(source, source));
        assertEquals(1, reads.get());
        assertEquals(1, result.finished().notes());
        assertEquals(1, result.finished().matchingNotes());
        assertEquals(2, result.finished().matches());
    }

    @Test void invalidRequestsAreRejectedBeforeSourcesAreRead() {
        assertThrows(IllegalArgumentException.class, () -> new NotesSearch.Request("", false, 10));
        assertThrows(IllegalArgumentException.class, () -> new NotesSearch.Request("x\ny", false, 10));
        assertThrows(IllegalArgumentException.class, () -> new NotesSearch.Request("x".repeat(4097), false, 10));
    }

    @Test void allSharedOptionsApplyToTitleAndBodyWithOneReadAndRoundTripTheirTypedCoordinates() {
        NoteDocument document = NoteDocument.parse("---\r\ntitle: '🙂 needle needles NEEDLE'\r\ncustom: needle\r\n---\r\n"
            + "🙂 needle needles NEEDLE\r\nnext needle\r\n", "plain.md");
        Object version = new Object();
        for (var mode : SearchOptions.MatchMode.values()) {
            String query = switch (mode) { case SUBSTRING -> "needle"; case WILDCARD -> "nee?le"; case REGEX -> "n(?:ee)dle"; };
            var reads = new AtomicInteger();
            var source = new NotesSearch.Source() {
                public String id() { return "note"; }
                public NotesSearch.Input read(NotesSearch.Control control) {
                    reads.incrementAndGet(); return new NotesSearch.Input(document, version);
                }
            };
            var events = new ArrayList<NotesSearch.Event>();
            var options = new SearchOptions(true, mode, true);
            var request = new NotesSearch.Request(query, options, 100);
            NotesSearch.run(request, List.of(source), () -> false, events::add);
            var result = result(events);
            assertSame(options, request.options());
            assertFalse(request.caseSensitive());
            assertEquals(1, reads.get(), mode.toString());
            assertEquals(5, result.hits().size(), mode.toString());
            assertEquals(1, result.finished().matchingNotes());
            assertEquals(2, result.hits().stream().filter(hit -> hit.kind() == NotesSearch.Kind.TITLE).count());
            for (NotesSearch.Hit hit : result.hits()) {
                var common = NotesSearch.commonMatch(hit);
                assertEquals(hit, NotesSearch.hit(common));
                assertSame(version, common.target().readVersion().token());
                assertThrows(IllegalStateException.class, common::line);
                assertTrue(hit.lineStart() >= 0);
            }
            assertEquals(NotesSearch.commonMatch(result.hits().get(2)).lineKey(), NotesSearch.commonMatch(result.hits().get(3)).lineKey());
            assertNotEquals(NotesSearch.commonMatch(result.hits().get(2)).lineKey(), NotesSearch.commonMatch(result.hits().get(4)).lineKey());
        }
    }

    @Test void aRejectedBodyCannotPublishTheAlreadyMatchingTitle() {
        var bad = source("bad", NoteDocument.parse("---\ntitle: needle\n---\n"
            + "x".repeat(NotesSearch.MAX_LINE_LENGTH + 1), "bad.md"), "rejected");
        Result result = search("needle", false, 100, List.of(bad, source("good", NoteDocument.parse("needle", "good.md"), "confirmed")));
        assertEquals(NotesSearch.Outcome.PARTIAL, result.finished().outcome());
        assertEquals(1, result.finished().skipped());
        assertEquals(List.of("good"), result.hits().stream().map(NotesSearch.Hit::id).toList(),
            "all projections share the source's publication fence");
    }

    @Test void invalidRegexFailsThroughTheSharedEngineBeforeReadingAnyNote() {
        var reads = new AtomicInteger();
        var source = new NotesSearch.Source() {
            public String id() { return "note"; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                reads.incrementAndGet(); throw new AssertionError("invalid regex must compile before reading");
            }
        };
        var events = new ArrayList<NotesSearch.Event>();
        NotesSearch.run(new NotesSearch.Request("[", new SearchOptions(false, SearchOptions.MatchMode.REGEX, false), 100),
            List.of(source), () -> false, events::add);
        var result = result(events);
        assertEquals(NotesSearch.Outcome.FAILED, result.finished().outcome());
        assertEquals(0, reads.get());
        assertTrue(result.hits().isEmpty());
        assertTrue(result.finished().reason().contains("regular expression"));
    }

    @Test void sharedSourcesExposeConfirmedTypedMatchesWithoutNotesSpecificExecution() {
        var events = new ArrayList<ProjectSearch.Event>();
        Object version = new Object();
        ProjectSearch.run(new ProjectSearch.Request("name", SearchOptions.DEFAULT, 100),
            NotesSearch.sources(List.of(source("empty", NoteDocument.parse("", "name.md"), version))), () -> false, events::add);
        var hits = events.stream().filter(ProjectSearch.Matches.class::isInstance).map(ProjectSearch.Matches.class::cast)
            .flatMap(batch -> batch.matches().stream()).toList();
        assertEquals(1, hits.size());
        assertEquals(ProjectSearch.ProjectionKind.TITLE, hits.get(0).range().kind());
        assertEquals(new ProjectSearch.LineKey(ProjectSearch.ProjectionKind.TITLE, 0), hits.get(0).lineKey());
        assertSame(version, hits.get(0).target().readVersion().token());
        assertEquals(0, NotesSearch.hit(hits.get(0)).bodyStart());
    }

    private static NotesSearch.Source source(String id, NoteDocument document, Object version) {
        return new NotesSearch.Source() {
            public String id() { return id; }
            public NotesSearch.Input read(NotesSearch.Control control) {
                control.checkpoint(); return new NotesSearch.Input(document, version);
            }
        };
    }
    private static Result search(String query, boolean caseSensitive, int maximumMatches, List<NotesSearch.Source> sources) {
        var events = new ArrayList<NotesSearch.Event>();
        NotesSearch.run(new NotesSearch.Request(query, caseSensitive, maximumMatches), sources, () -> false, events::add);
        return result(events);
    }
    private static Result result(List<NotesSearch.Event> events) {
        var hits = new ArrayList<NotesSearch.Hit>();
        var issues = new ArrayList<NotesSearch.Issue>();
        NotesSearch.Finished finished = null;
        for (NotesSearch.Event event : events) {
            if (event instanceof NotesSearch.Matches batch) hits.addAll(batch.hits());
            else if (event instanceof NotesSearch.Issue issue) issues.add(issue);
            else if (event instanceof NotesSearch.Finished terminal) finished = terminal;
        }
        assertNotNull(finished);
        return new Result(List.copyOf(hits), List.copyOf(issues), finished);
    }
    private record Result(List<NotesSearch.Hit> hits, List<NotesSearch.Issue> issues, NotesSearch.Finished finished) {}
}
