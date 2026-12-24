package dev.tuink.editor.highlight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.highlight.LexicalScanner.Quote;
import dev.tuink.editor.highlight.LexicalScanner.Range;
import java.util.List;
import org.junit.jupiter.api.Test;

class GenericLexicalScannerTest {
    private final LexicalScanner scanner = new GenericLexicalScanner(LexicalConfig.GENERIC);

    @Test
    void adjacentExclusionsMergeAcrossDelimitersButRetainIndividualQuotePairs() {
        var open = scanner.scan("/*", 2, null);
        var empty = scanner.scan("", 0, open.endState());
        assertTrue(empty.excludedRanges().isEmpty());

        String text = "*/'a'\"b\"`x`/**/()//";
        var result = scanner.scan(text, text.length(), empty.endState());

        assertTrue(result.contextKnown());
        assertEquals(List.of(new Range(0, 15), new Range(17, 19)), result.excludedRanges());
        assertEquals(List.of(new Quote(2, 4), new Quote(5, 7)), result.quotes());
    }

    @Test
    void partialLineKeepsClosedQuotesButCannotProveAnUnclosedQuote() {
        String text = "'a'\"b";
        var partial = scanner.scan(text, 4, null);
        assertFalse(partial.contextKnown());
        assertEquals(List.of(new Range(0, 4)), partial.excludedRanges());
        assertEquals(List.of(new Quote(0, 2)), partial.quotes());

        var complete = scanner.scan(text, text.length(), null);
        assertEquals(List.of(new Quote(0, 2), new Quote(3, -1)), complete.quotes());
    }

    @Test
    void quoteLimitStopsBeforeTheNextDelimiterEvenInsideOneContinuousRange() {
        String quotes = "\"\"".repeat(LexicalScanner.MAX_QUOTES);
        String prefix = quotes + "/**/";
        String text = prefix + "'x'";
        var result = scanner.scan(text, text.length(), null);

        assertSame(LexicalScanner.State.UNKNOWN, result.endState());
        assertEquals(prefix.length(), result.scannedCodeUnits());
        assertEquals(List.of(new Range(0, prefix.length())), result.excludedRanges());
        assertEquals(LexicalScanner.MAX_QUOTES, result.quotes().size());
        assertEquals(new Quote(quotes.length() - 2, quotes.length() - 1), result.quotes().getLast());
    }

    @Test
    void lastAllowedRangeCanGrowUntilTheNextDisjointExclusion() {
        String prefix = "/**/ ".repeat(LexicalScanner.MAX_EXCLUDED_RANGES - 1);
        String last = "/**/\"x\"/**/";
        String allowed = prefix + last + "()";
        var complete = scanner.scan(allowed, allowed.length(), null);
        assertTrue(complete.contextKnown());
        assertEquals(LexicalScanner.MAX_EXCLUDED_RANGES, complete.excludedRanges().size());
        assertEquals(new Range(prefix.length(), prefix.length() + last.length()), complete.excludedRanges().getLast());

        String text = allowed + "'y'";
        var partial = scanner.scan(text, text.length(), null);
        assertSame(LexicalScanner.State.UNKNOWN, partial.endState());
        assertEquals(allowed.length(), partial.scannedCodeUnits());
        assertEquals(complete.excludedRanges(), partial.excludedRanges());
        assertEquals(complete.quotes(), partial.quotes());
    }
}
