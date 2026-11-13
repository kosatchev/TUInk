package dev.tuink.project.search;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProjectSearchTest {
    @Test void coldSnapshotSourcesUseDetachedReadsAndKeepCancellationAndLineLimits() {
        var cancelled = new AtomicBoolean();
        var reads = new AtomicInteger();
        var cancelAfter = new AtomicInteger(Integer.MAX_VALUE);
        var maximumLines = new AtomicInteger(2);
        var oversized = new AtomicBoolean();
        java.util.function.Supplier<ProjectSearch.Source> source = () -> {
            int count = maximumLines.get();
            boolean longLine = oversized.get();
            ImmutableLineSource cold = new ImmutableLineSource() {
            @Override public int lineCount() { return count; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("search used the nonblocking owner port"); }
            @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
                operation.checkCancelled();
                assertFalse(operation.cancelled());
                if (reads.incrementAndGet() == cancelAfter.get()) cancelled.set(true);
                operation.checkCancelled();
                return ImmutableText.of(longLine ? "x".repeat(ProjectSearch.MAX_LINE_LENGTH + 1) : "needle " + line);
            }
            };
            var snapshot = DocumentSnapshot.fromSource(new DocumentId("cold-open-buffer"), 7, cold);
            return ProjectSearch.snapshot("open", "open", null, snapshot, DocumentOpenMode.UTF_8);
        };
        var request = new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 100);
        ArrayList<ProjectSearch.Event> events = new ArrayList<>();
        ProjectSearch.run(request, (control, visitor) -> visitor.accept(source.get()), cancelled::get, events::add);
        assertEquals(2, reads.get());
        assertEquals(ProjectSearch.Outcome.COMPLETE, ((ProjectSearch.Finished) events.getLast()).outcome());
        assertEquals(2, ((ProjectSearch.Finished) events.getLast()).matches());

        events.clear(); reads.set(0); maximumLines.set(1_000_000_000); cancelAfter.set(3);
        assertDoesNotThrow(() -> ProjectSearch.run(request, (control, visitor) -> visitor.accept(source.get()), cancelled::get, events::add));
        assertEquals(3, reads.get(), "cancellation inside a detached source must stop before reading the remaining document");
        assertTrue(events.stream().noneMatch(event -> event instanceof ProjectSearch.Finished
            || event instanceof ProjectSearch.Issue || event instanceof ProjectSearch.Matches),
            "a cancelled generation must keep the existing no-terminal-event contract and publish no partial source matches");

        events.clear(); reads.set(0); maximumLines.set(2); cancelled.set(false);
        cancelAfter.set(Integer.MAX_VALUE); oversized.set(true);
        ProjectSearch.run(request, (control, visitor) -> visitor.accept(source.get()), cancelled::get, events::add);
        assertEquals(1, reads.get());
        assertEquals(ProjectSearch.Outcome.PARTIAL, ((ProjectSearch.Finished) events.getLast()).outcome());
        assertTrue(events.stream().anyMatch(event -> event instanceof ProjectSearch.Issue issue
            && issue.reason().contains("1 Mi")), "unknown aggregate lengths must still obey the per-line limit");
    }

    private ProjectSearch.Source source(String key, List<String> lines) {
        return ProjectSearch.snapshot(key, key, null, new DocumentSnapshot(new DocumentId(key), 1, lines), DocumentOpenMode.UTF_8);
    }
    @Test void sourcePortsWorkWithoutAFilesystemOrEditorSession() {
        ArrayList<ProjectSearch.Event> events = new ArrayList<>();
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 100),
            (control, visitor) -> visitor.accept(source("virtual", List.of("🙂needle", "needle"))), () -> false, events::add);
        var matches = events.stream().filter(ProjectSearch.Matches.class::isInstance).map(ProjectSearch.Matches.class::cast)
            .flatMap(batch -> batch.matches().stream()).toList();
        assertEquals(List.of(2, 0), matches.stream().map(ProjectSearch.Match::start).toList());
        assertEquals(ProjectSearch.Outcome.COMPLETE, ((ProjectSearch.Finished) events.getLast()).outcome());
    }
    @Test void aFailedSourcePublishesNoPartialMatchesAndOtherSourcesContinue() {
        ArrayList<ProjectSearch.Event> events = new ArrayList<>();
        ProjectSearch.Source broken = new ProjectSearch.Source() {
            public String key() { return "broken"; }
            public String label() { return "broken"; }
            public DocumentResource resource() { return null; }
            public ProjectSearch.ReadVersion read(ProjectSearch.Control control, ProjectSearch.Lines lines) throws IOException {
                lines.accept(0, "needle"); throw new IOException("source changed");
            }
        };
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 100), (control, visitor) -> {
            visitor.accept(broken); visitor.accept(source("valid", List.of("needle")));
        }, () -> false, events::add);
        var matches = events.stream().filter(ProjectSearch.Matches.class::isInstance).map(ProjectSearch.Matches.class::cast)
            .flatMap(batch -> batch.matches().stream()).toList();
        assertEquals(1, matches.size()); assertEquals("valid", matches.getFirst().target().key());
        assertEquals(ProjectSearch.Outcome.PARTIAL, ((ProjectSearch.Finished) events.getLast()).outcome());
    }
    @Test void retainedResultMemoryBoundsTheSearchIndependentlyOfTheCountSetting() {
        ArrayList<ProjectSearch.Event> events = new ArrayList<>();
        ProjectSearch.run(new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 100_000),
            (control, visitor) -> visitor.accept(source("many", java.util.Collections.nCopies(100_000, "needle"))), () -> false, events::add);
        var finished = (ProjectSearch.Finished) events.getLast();
        assertEquals(ProjectSearch.Outcome.LIMIT, finished.outcome());
        assertTrue(finished.matches() > 0 && finished.matches() < 100_000);
    }

    @Test void cancellationWhileDeliveringAnInvalidQueryFailureDoesNotEscapeTheWorker() {
        var request = new ProjectSearch.Request("[", new SearchOptions(false, SearchOptions.MatchMode.REGEX), 100);
        assertDoesNotThrow(() -> ProjectSearch.run(request, (control, visitor) -> {}, () -> false, event -> {
            if (event instanceof ProjectSearch.Finished finished) {
                assertEquals(ProjectSearch.Outcome.FAILED, finished.outcome());
                throw new CancellationException("superseded while publishing the error");
            }
        }));
    }

    @Test void cancellationWhileDeliveringALimitCompletionDoesNotEscapeTheWorker() {
        var request = new ProjectSearch.Request("needle", SearchOptions.DEFAULT, 1);
        assertDoesNotThrow(() -> ProjectSearch.run(request,
            (control, visitor) -> visitor.accept(source("limited", List.of("needle needle"))), () -> false, event -> {
                if (event instanceof ProjectSearch.Finished finished) {
                    assertEquals(ProjectSearch.Outcome.LIMIT, finished.outcome());
                    throw new CancellationException("superseded while publishing the limit");
                }
            }));
    }
}
