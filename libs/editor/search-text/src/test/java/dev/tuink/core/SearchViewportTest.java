package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.search.SearchOptions;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchViewportTest {
    @Test void aDenseFirstSymbolRetainsOnlyVisibleResultsAtADistantViewport() {
        Repeated source = new Repeated(100_000_000, 'a');
        var scanner = SearchMatcher.compile("a", SearchOptions.DEFAULT).windowScanner();
        var found = scanner.findIntersecting(source, 90_000_000, 90_000_080, 512,
            SearchOperationContext.unlimited());
        assertEquals(80, found.size());
        assertEquals(new SearchMatcher.Match(90_000_000, 90_000_001), found.get(0));
        assertTrue(source.reads < 256, "A viewport must not count ninety million earlier hits");
        assertTrue(scanner.retainedBytes() < 8192);
        assertFalse(scanner.pending());
    }

    @Test void anAbsentLiteralDoesNotReadTheWholeLongLineToPaintOneWindow() {
        Repeated source = new Repeated(100_000_000, 'a');
        var scanner = SearchMatcher.compile("needle", SearchOptions.DEFAULT).windowScanner();
        assertEquals(List.of(), scanner.findIntersecting(source, 90_000_000, 90_000_080, 512,
            SearchOperationContext.unlimited()));
        assertTrue(source.reads < 256);
        assertFalse(scanner.pending());
    }

    @Test void overlappingLiteralsResumeCanonicalPrefixWorkAndCacheAnUnchangedWindow() {
        String source = "x" + "a".repeat(20_000);
        var matcher = SearchMatcher.compile("aa", SearchOptions.DEFAULT);
        var scanner = matcher.windowScanner();
        List<SearchMatcher.Match> actual;
        int frames = 0;
        do {
            long before = scanner.scannedCodePoints();
            actual = scanner.findIntersecting(source, 10_000, 10_080, 128,
                SearchOperationContext.unlimited());
            assertTrue(scanner.scannedCodePoints() - before <= 128);
            assertTrue(++frames < 100);
        } while (scanner.pending());
        assertEquals(matcher.findIntersecting(source, 10_000, 10_080), actual);
        assertTrue(scanner.scannedCodePoints() < 10_100);
        long before = scanner.scannedCodePoints();
        assertSame(actual, scanner.findIntersecting(source, 10_000, 10_080, 128,
            SearchOperationContext.unlimited()));
        assertEquals(before, scanner.scannedCodePoints());
        assertTrue(scanner.retainedBytes() < 8192);
    }

    @Test void caseFoldingAndWholeWordBoundariesUseTheOriginalUnicodeLine() {
        String source = "𐐀𐐨 𐐀 𐐨x 𐐨 ";
        for (boolean wholeWord : List.of(false, true)) {
            var matcher = SearchMatcher.compile("𐐀", new SearchOptions(true,
                SearchOptions.MatchMode.SUBSTRING, wholeWord));
            var scanner = matcher.windowScanner();
            assertEquals(matcher.findIntersecting(source, 3, 12),
                scanner.findIntersecting(source, 3, 12, 512, SearchOperationContext.unlimited()));
        }
    }

    @Test void expensiveOptionalRegexRefusesOncePerWindowWithoutLosingFullSourceAnchors() {
        var matcher = SearchMatcher.compile("z$", new SearchOptions(false, SearchOptions.MatchMode.REGEX));
        var scanner = matcher.windowScanner();
        Repeated source = new Repeated(10_000_000, 'a');
        assertTrue(scanner.findIntersecting(source, 0, 80, 512, SearchOperationContext.unlimited()).isEmpty());
        assertTrue(scanner.refused());
        int reads = source.reads;
        scanner.findIntersecting(source, 0, 80, 512, SearchOperationContext.unlimited());
        assertEquals(reads, source.reads, "An unchanged refused window must not retry on every frame");
        String shortLine = "abc z";
        var shortScanner = matcher.windowScanner();
        assertEquals(List.of(new SearchMatcher.Match(4, 5)),
            shortScanner.findIntersecting(shortLine, 3, 5, 512, SearchOperationContext.unlimited()));
        assertFalse(shortScanner.refused());
    }

    @Test void longCountStreamsDenseResultsWithoutBuildingTheirRanges() {
        var matcher = SearchMatcher.compile("a", SearchOptions.DEFAULT);
        assertEquals(1_000_000L, matcher.countMatchesLong(new Repeated(1_000_000, 'a')));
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
        @Override public CharSequence subSequence(int start, int end) {
            return new Repeated(end - start, value);
        }
    }
}
