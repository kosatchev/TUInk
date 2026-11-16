package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.search.SearchOptions;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SingleCodePointCountTest {
    @Test void asciiAndUnicodeCountsAndFirstRangesAgreeWithCanonicalSearch() {
        List<String> sources = List.of("", "aaaa A a _a a_ 1a a1", "S s ſ K k K I i İ ı Σ σ ς ß ẞ",
            "𐐀𐐨 𐐀 𐐨x x𐐀 🙂🙂 🙂", "a\u0301 \u0301 a\u0301b é 中中 中");
        List<String> queries = List.of("a", "A", "s", "ſ", "k", "K", "i", "İ", "Σ", "ß", "𐐀", "🙂", "\u0301", "中", " ");
        for (String source : sources) for (String query : queries)
            for (boolean insensitive : List.of(false, true)) for (boolean word : List.of(false, true)) {
                var matcher = SearchMatcher.compile(query,
                    new SearchOptions(insensitive, SearchOptions.MatchMode.SUBSTRING, word));
                var canonical = matcher.findAll(source);
                String description = query + " in " + source + ": insensitive=" + insensitive + ", word=" + word;
                assertEquals((long) canonical.size(), matcher.countMatchesLong(source), description);
                var summary = matcher.countSummary(source);
                assertEquals((long) canonical.size(), summary.count(), description);
                assertEquals(canonical.isEmpty() ? null : canonical.get(0), summary.first(), description);
            }
    }

    @Test void denseAsciiCountDoesNotMaterializeOrRevisitTheSource() {
        Repeated source = new Repeated(1_000_000, 'a');
        var matcher = SearchMatcher.compile("a", SearchOptions.DEFAULT);
        assertEquals(1_000_000L, matcher.countMatchesLong(source, SearchOperationContext.bounded(0)));
        assertEquals(1_000_000, source.reads);
        source.reads = 0;
        var summary = matcher.countSummary(source);
        assertEquals(1_000_000L, summary.count());
        assertEquals(new SearchMatcher.Match(0, 1), summary.first());
        assertEquals(1_000_000, source.reads);
    }

    @Test void singleSymbolCountingChecksCancellationWithinOneLargeLine() {
        Repeated source = new Repeated(1_000_000, 'a');
        AtomicInteger checkpoints = new AtomicInteger();
        var context = SearchOperationContext.cancellable(0, () -> checkpoints.incrementAndGet() > 8);
        var matcher = SearchMatcher.compile("a", SearchOptions.DEFAULT, context);
        assertThrows(CancellationException.class, () -> matcher.countMatchesLong(source, context));
        assertTrue(source.reads < 100_000, "Cancellation must stop a dense scan promptly");
    }

    @Test void summaryPreservesOtherModesIncludingEmptyRegexResults() {
        for (var mode : SearchOptions.MatchMode.values()) {
            String query = mode == SearchOptions.MatchMode.REGEX ? "a*" : mode == SearchOptions.MatchMode.WILDCARD ? "a?" : "aa";
            var matcher = SearchMatcher.compile(query, new SearchOptions(false, mode));
            var canonical = matcher.findAll("aaa aa");
            var summary = matcher.countSummary("aaa aa");
            assertEquals((long) canonical.size(), summary.count());
            assertEquals(canonical.isEmpty() ? null : canonical.get(0), summary.first());
        }
        var empty = SearchMatcher.compile("^$", new SearchOptions(false, SearchOptions.MatchMode.REGEX)).countSummary("");
        assertEquals(new SearchMatcher.CountSummary(1, new SearchMatcher.Match(0, 0)), empty);
        assertEquals(new SearchMatcher.CountSummary(0, null), SearchMatcher.compile("", SearchOptions.DEFAULT).countSummary("abc"));
        assertEquals(0, SearchMatcher.compile("a", SearchOptions.DEFAULT).countSummary(null).count());
        assertEquals(Integer.MAX_VALUE + 7L,
            new SearchMatcher.CountSummary(Integer.MAX_VALUE + 7L, new SearchMatcher.Match(0, 1)).count());
    }

    private static final class Repeated implements CharSequence {
        private final int length;
        private final char value;
        private int reads;
        private Repeated(int length, char value) { this.length = length; this.value = value; }
        @Override public int length() { return length; }
        @Override public char charAt(int index) {
            if (index < 0 || index >= length) throw new IndexOutOfBoundsException(index);
            reads++;
            return value;
        }
        @Override public CharSequence subSequence(int start, int end) { throw new AssertionError("Counting copied a range"); }
        @Override public String toString() { throw new AssertionError("Counting materialized the source"); }
    }
}
