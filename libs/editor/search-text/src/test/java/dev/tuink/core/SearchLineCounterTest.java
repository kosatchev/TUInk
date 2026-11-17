package dev.tuink.core;

import dev.tuink.editor.search.SearchOptions;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SearchLineCounterTest {
    @Test void reusedScratchKeepsCanonicalUnicodeAndPatternSemantics() {
        var lines = List.of("", "aAaAa", "ababa aa a_a aa", "😀a😀😀", "İıIiKKkΣσς",
            "a\u0301 aa\u0301", "one two words", "aaaa", "a b a", "<a>");
        for (var mode : SearchOptions.MatchMode.values()) for (boolean insensitive : List.of(false, true))
            for (boolean word : List.of(false, true)) for (String query : List.of("a", "aa", "aba", "😀",
                "i", "k", "σ", "?", "*a*", "a?a", "a+", "(?=a)", "^$")) {
                SearchMatcher matcher;
                try { matcher = SearchMatcher.compile(query, new SearchOptions(insensitive, mode, word)); }
                catch (SearchPatternException invalid) { continue; }
                var counter = matcher.lineCounter();
                for (String line : lines) {
                    var expected = matcher.findAll(line, SearchOperationContext.unlimited());
                    assertEquals(expected.size(), counter.count(line, SearchOperationContext.unlimited()),
                        () -> mode + " " + query + " " + line);
                    assertEquals(expected.isEmpty() ? -1 : expected.getFirst().startUtf16(), counter.firstStartUtf16());
                    assertEquals(expected.isEmpty() ? -1 : expected.getFirst().endUtf16(), counter.firstEndUtf16());
                }
            }
    }

    @Test void aBorrowedViewCanBeInvalidatedImmediatelyAfterCounting() {
        var view = new CharSequence() {
            String value = "😀aa aa";
            @Override public int length() { return value.length(); }
            @Override public char charAt(int index) { return value.charAt(index); }
            @Override public CharSequence subSequence(int start, int end) { throw new AssertionError("No copies"); }
            @Override public String toString() { throw new AssertionError("No flattening"); }
        };
        var counter = SearchMatcher.compile("aa", SearchOptions.DEFAULT).lineCounter();
        assertEquals(2, counter.count(view, SearchOperationContext.unlimited()));
        view.value = null;
        assertEquals(2, counter.firstStartUtf16());
        assertEquals(4, counter.firstEndUtf16());
        view.value = "z";
        assertEquals(0, counter.count(view, SearchOperationContext.unlimited()));
        assertEquals(-1, counter.firstStartUtf16());
        assertEquals(-1, counter.firstEndUtf16());
        view.value = "aa";
        assertEquals(1, counter.count(view, SearchOperationContext.unlimited()));
        assertEquals(0, counter.firstStartUtf16());
    }

    @Test void aCancelledLiteralScanLeavesScratchReusableForTheNextLine() {
        var cancelled = new AtomicBoolean();
        CharSequence source = new CharSequence() {
            @Override public int length() { return 1_000_000; }
            @Override public char charAt(int index) { if (index >= 20_000) cancelled.set(true); return 'a'; }
            @Override public CharSequence subSequence(int start, int end) { throw new AssertionError(); }
        };
        var counter = SearchMatcher.compile("aa", SearchOptions.DEFAULT).lineCounter();
        assertThrows(CancellationException.class, () -> counter.count(source,
            SearchOperationContext.cancellable(Long.MAX_VALUE, cancelled::get)));
        assertEquals(1, counter.count("aa", SearchOperationContext.unlimited()));
        assertEquals(0, counter.firstStartUtf16());
        assertEquals(2, counter.firstEndUtf16());
    }

    @Test void firstMatchIsPublishedBeforeTheRemainingLineCompletes() {
        for (String query : List.of("a", "aa", "a+")) {
            var options = new SearchOptions(false, query.equals("a+")
                ? SearchOptions.MatchMode.REGEX : SearchOptions.MatchMode.SUBSTRING);
            var counter = SearchMatcher.compile(query, options).lineCounter();
            var cancelled = new AtomicBoolean();
            int[] calls = {0};
            assertThrows(CancellationException.class, () -> counter.count("aa ".repeat(100_000),
                SearchOperationContext.cancellable(Long.MAX_VALUE, cancelled::get), (start, end) -> {
                    assertEquals(0, start); assertTrue(end > start);
                    calls[0]++; cancelled.set(true);
                }));
            assertEquals(1, calls[0]);
            assertEquals(0, counter.count("z", SearchOperationContext.unlimited()));
        }
    }
}
