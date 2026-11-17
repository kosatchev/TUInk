package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.search.SearchOptions;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchPrefixHorizonTest {
    @Test void boundedPatternsKeepCanonicalUnicodeAndWholeWordMatchesOnClippedPrefixes() {
        String source = "𐐀a 𐐨a aa aab ab aaa 12 λa " + "ab ".repeat(10_000);
        for (boolean wholeWord : List.of(false, true)) {
            for (var pattern : List.of(
                new Query("a?", SearchOptions.MatchMode.WILDCARD),
                new Query("?a", SearchOptions.MatchMode.WILDCARD),
                new Query("aa", SearchOptions.MatchMode.WILDCARD),
                new Query("𐐀.", SearchOptions.MatchMode.REGEX),
                new Query("[a-z]{1,3}", SearchOptions.MatchMode.REGEX),
                new Query("a?a", SearchOptions.MatchMode.REGEX),
                new Query("\\d{2}", SearchOptions.MatchMode.REGEX),
                new Query("\\x{10400}a", SearchOptions.MatchMode.REGEX),
                new Query("^..", SearchOptions.MatchMode.REGEX))) {
                var matcher = SearchMatcher.compile(pattern.text(), new SearchOptions(true, pattern.mode(), wholeWord));
                int lookAhead = matcher.prefixLookAheadUtf16();
                assertTrue(lookAhead >= 0, pattern.toString());
                for (int end = 1; end < 28; end++) {
                    int clipped = end + lookAhead;
                    if (Character.isHighSurrogate(source.charAt(clipped - 1))) clipped++;
                    String prefix = source.substring(0, clipped);
                    assertEquals(matcher.findIntersecting(source, 0, end), matcher.findIntersecting(prefix, 0, end),
                        pattern + " end=" + end + " wholeWord=" + wholeWord);
                    assertEquals(matcher.findIntersecting(source, 0, end),
                        matcher.windowScanner().findIntersecting(prefix, 0, end, 8192, SearchOperationContext.unlimited()));
                }
            }
        }
    }

    @Test void suffixSensitiveAndUnprovedSyntaxKeepTheCompleteInputPath() {
        for (String query : List.of("a$", "a\\z", "a.*", "a+", "a{2,}", "a(?=b)", "a(?!b)",
            "(?<=a)b", "(a)\\1", "a|b", "\\X", "\\R", "(?i)a", "[a-z&&[^b]]", "\\Qab\\E")) {
            var matcher = SearchMatcher.compile(query, new SearchOptions(false, SearchOptions.MatchMode.REGEX));
            assertEquals(-1, matcher.prefixLookAheadUtf16(), query);
        }
        var glob = SearchMatcher.compile("a*b", new SearchOptions(false, SearchOptions.MatchMode.WILDCARD));
        assertEquals(-1, glob.prefixLookAheadUtf16());
    }

    @Test void finiteRegexAndGlobScanOnlyTheRequiredPrefixOfAnAbsentLongLine() {
        CharSequence source = new CharSequence() {
            @Override public int length() { return 100_000_000; }
            @Override public char charAt(int index) {
                assertTrue(index < 100, "a finite viewport must not inspect the distant suffix");
                return 'a';
            }
            @Override public CharSequence subSequence(int start, int end) { throw new AssertionError("No source copy"); }
        };
        for (var pattern : List.of(new Query("z?", SearchOptions.MatchMode.WILDCARD),
            new Query("z.{0,3}", SearchOptions.MatchMode.REGEX))) {
            var matcher = SearchMatcher.compile(pattern.text(), new SearchOptions(false, pattern.mode()));
            var scanner = matcher.windowScanner();
            assertEquals(List.of(), scanner.findIntersecting(source, 0, 80, 8192, SearchOperationContext.unlimited()));
            assertFalse(scanner.refused());
        }
    }

    private record Query(String text, SearchOptions.MatchMode mode) {}
}
