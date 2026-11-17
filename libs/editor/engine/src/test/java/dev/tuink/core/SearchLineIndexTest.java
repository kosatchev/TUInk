package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

class SearchLineIndexTest {
    @Test void aCompletedRareCountSupportsNextPreviousAndWrapWithoutReadingTheSourceAgain() {
        var source = new CountingSource(100_000, line -> line == 99_999 ? "prefix needle" : "noise");
        var document = snapshot("navigation-owner", 7, source);
        // The count's wrapper/document id is intentionally different from the actual editor snapshot.
        var counted = index(List.of(snapshot("count-wrapper", 7, source)), "needle", SearchOptions.DEFAULT, true);
        assertEquals(1, counted.retainedLines());
        source.forbidReads = true;
        var navigator = new TabSearch.Navigator();
        ViewSnapshot view = view(document, new TextPosition(0, 0), null);
        for (boolean next : new boolean[] {true, true, false, true, false}) {
            var found = find(navigator, List.of(document), 0, view, "needle", SearchOptions.DEFAULT, next, counted);
            assertEquals(new TextPosition(99_999, 7), found.anchor());
            assertEquals(new TextPosition(99_999, 13), found.cursor());
            view = view(document, found.cursor(), found.anchor());
        }
    }

    @Test void lineOnlyHintsStillReadAtMostTheMatchingLine() {
        var source = new CountingSource(30_000, line -> line == 29_999 ? "needle" : "noise");
        var document = snapshot("line-only", 0, source);
        var counted = index(List.of(document), "needle", SearchOptions.DEFAULT, false);
        source.reads = 0;
        var found = find(new TabSearch.Navigator(), List.of(document), 0,
            view(document, new TextPosition(0, 0), null), "needle", SearchOptions.DEFAULT, true, counted);
        assertEquals(29_999, found.anchor().line());
        assertEquals(1, source.reads);
    }

    @Test void aZeroMatchCountSkipsEveryLineAndStillHonorsCancellation() {
        var source = new CountingSource(10_000, line -> "noise");
        var document = snapshot("empty-results", 0, source);
        var counted = index(List.of(document), "needle", SearchOptions.DEFAULT, true);
        assertEquals(0, counted.retainedLines());
        source.forbidReads = true;
        for (boolean next : new boolean[] {false, true})
            assertNull(find(new TabSearch.Navigator(), List.of(document), 0,
                view(document, new TextPosition(5000, 2), null), "needle", SearchOptions.DEFAULT, next, counted));
        assertThrows(CancellationException.class, () -> new TabSearch.Navigator().findAcrossSnapshots(
            List.of(document), 0, view(document, new TextPosition(0, 0), null), "needle", SearchOptions.DEFAULT,
            true, counted, operation(), SearchOperationContext.cancellable(Long.MAX_VALUE, () -> true)));
    }

    @Test void denseCountsRetainOnlyTheEdgesAndPreserveUnknownMiddleTraversal() {
        var source = new CountingSource(1000, line -> line % 2 == 0 ? "needle" : "noise");
        var document = snapshot("dense", 0, source);
        var counted = index(List.of(document), "needle", SearchOptions.DEFAULT, true);
        assertEquals(SearchLineIndex.LINES_PER_DOCUMENT, counted.retainedLines());
        var navigator = new TabSearch.Navigator();
        source.reads = 0;
        // The first/last 32 matching lines cannot claim that the unrecorded middle is empty.
        var found = find(navigator, List.of(document), 0, view(document, new TextPosition(499, 0), null),
            "needle", SearchOptions.DEFAULT, true, counted);
        assertEquals(new TextPosition(500, 0), found.anchor());
        assertEquals(2, source.reads);
        source.forbidReads = true;
        assertEquals(998, find(navigator, List.of(document), 0,
            view(document, new TextPosition(999, 0), null), "needle", SearchOptions.DEFAULT, false, counted).anchor().line());
    }

    @Test void sourceReplacementRevisionQueryAndOptionsCannotReuseOldHints() {
        var original = new CountingSource(10, line -> line == 9 ? "needle" : line == 0 ? "NEEDLE other" : "noise");
        var document = snapshot("changing", 0, original);
        var counted = index(List.of(document), "needle", SearchOptions.DEFAULT, true);
        var replacement = new CountingSource(10, line -> line == 0 ? "needle" : "noise");
        var replaced = snapshot("changing", 0, replacement);
        assertEquals(0, find(new TabSearch.Navigator(), List.of(replaced), 0,
            view(replaced, new TextPosition(0, 0), null), "needle", SearchOptions.DEFAULT, true, counted).anchor().line());
        assertEquals(1, replacement.reads);

        original.reads = 0;
        var revised = snapshot("changing", 1, original);
        assertEquals(9, find(new TabSearch.Navigator(), List.of(revised), 0,
            view(revised, new TextPosition(0, 0), null), "needle", SearchOptions.DEFAULT, true, counted).anchor().line());
        assertEquals(10, original.reads, "A different revision must fall back to the actual traversal");
        assertEquals(0, find(new TabSearch.Navigator(), List.of(document), 0,
            view(document, new TextPosition(0, 0), null), "other", SearchOptions.DEFAULT, true, counted).anchor().line());
        assertEquals(0, find(new TabSearch.Navigator(), List.of(document), 0,
            view(document, new TextPosition(0, 0), null), "needle",
            new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING), true, counted).anchor().line());
    }

    @Test void cachedNavigationAgreesWithCanonicalTraversalAcrossTabsOffsetsAndSelectedMatches() {
        for (var specification : List.of(
                new Query("needle", SearchOptions.DEFAULT),
                new Query("ana", SearchOptions.DEFAULT),
                new Query("a*", new SearchOptions(false, SearchOptions.MatchMode.REGEX)),
                new Query("n?edle", new SearchOptions(true, SearchOptions.MatchMode.WILDCARD)))) {
            var documents = List.of(
                snapshot("first", 0, ImmutableLineSources.fromStrings(List.of("needle banana needle", ""))),
                snapshot("second", 0, ImmutableLineSources.fromStrings(List.of("noise", "NEEDLE"))),
                snapshot("third", 0, ImmutableLineSources.fromStrings(List.of("", "needle"))));
            var counted = index(documents, specification.text, specification.options, true);
            for (int initial = 0; initial < documents.size(); initial++) {
                for (boolean next : new boolean[] {false, true}) {
                    int active = initial;
                    DocumentSnapshot document = documents.get(active);
                    ViewSnapshot current = view(document, new TextPosition(0, 0), null);
                    for (int step = 0; step < 8; step++) {
                        var expected = TabSearch.findAcrossViews(documents.stream().map(d -> d.forRead(operation())).toList(),
                            active, current, specification.text, specification.options, next, SearchOperationContext.unlimited());
                        var actual = find(new TabSearch.Navigator(), documents, active, current,
                            specification.text, specification.options, next, counted);
                        assertEquals(expected, actual, specification + " active=" + active + " next=" + next);
                        if (actual == null) break;
                        active = actual.tabIndex();
                        document = documents.get(active);
                        current = view(document, actual.cursor(), actual.anchor());
                    }
                }
            }
        }
    }

    @Test void aPartialOrOutOfOrderScanCannotPublishAnIndex() {
        var document = new DocumentSnapshot(new DocumentId("builder"), 0, List.of("needle", "noise"));
        var partial = new SearchLineIndex.Builder(List.of(document), "needle", SearchOptions.DEFAULT);
        partial.recordLine(0, 0, 1, 0, 6);
        assertThrows(IllegalStateException.class, partial::build);
        assertThrows(IllegalArgumentException.class, () -> partial.recordLine(0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> partial.recordLine(0, 1, -1));
        partial.recordLine(0, 1, 0);
        assertEquals(1, partial.build().retainedLines());
    }

    private static SearchLineIndex index(List<DocumentSnapshot> documents, String query, SearchOptions options, boolean spans) {
        var builder = new SearchLineIndex.Builder(documents, query, options);
        SearchMatcher matcher = SearchMatcher.compile(query, options);
        for (int at = 0; at < documents.size(); at++) {
            var document = documents.get(at);
            for (int line = 0; line < document.lineCount(); line++) {
                var text = document.lineText(line);
                long count = matcher.countMatchesLong(text, SearchOperationContext.unlimited());
                var first = spans && count == 1 ? matcher.findFirstAtOrAfter(text, 0) : null;
                builder.recordLine(at, line, count, first == null ? -1 : first.startUtf16(), first == null ? -1 : first.endUtf16());
            }
        }
        return builder.build();
    }

    private static TabSearch.ViewMatch find(TabSearch.Navigator navigator, List<DocumentSnapshot> documents, int active,
            ViewSnapshot view, String query, SearchOptions options, boolean next, SearchLineIndex counted) {
        return navigator.findAcrossSnapshots(documents, active, view, query, options, next,
            counted, operation(), SearchOperationContext.unlimited());
    }

    private static DocumentSnapshot snapshot(String id, long revision, ImmutableLineSource source) {
        return DocumentSnapshot.fromSource(new DocumentId(id), revision, source);
    }

    private static ViewSnapshot view(DocumentSnapshot document, TextPosition cursor, TextPosition anchor) {
        return new ViewSnapshot(document.documentId(), new ViewId(1), document.revision(), 0, cursor, anchor);
    }

    private static StorageOperation operation() { return new StorageOperation(StorageOperation.Phase.STAGING); }
    private record Query(String text, SearchOptions options) {}

    private static final class CountingSource implements ImmutableLineSource {
        private final int lines;
        private final IntFunction<String> text;
        private int reads;
        private boolean forbidReads;
        CountingSource(int lines, IntFunction<String> text) { this.lines = lines; this.text = text; }
        @Override public int lineCount() { return lines; }
        @Override public ImmutableText lineText(int line) {
            if (forbidReads) throw new AssertionError("A completed count already resolved this navigation range");
            reads++;
            return ImmutableText.of(text.apply(line));
        }
    }
}
